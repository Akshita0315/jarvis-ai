"""Measures how long each stage of a command takes, on this laptop only.

    python -m voice.tracing          start JARVIS with timing
    python -m voice.tracing report   show the timings of the last 7 days

The assistant itself knows nothing about this: attach() puts a stopwatch around
its functions, and "python -m voice.assistant" runs without one.

Only names, numbers and times are kept, never what was said, in
voice/private/traces/ for 14 days. While JARVIS runs, Prometheus can read the
same numbers at http://127.0.0.1:9464/metrics. See docs/evals.md.
"""

import functools
import json
import sys
import threading
import time
from collections import defaultdict
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from opentelemetry import metrics, trace
from opentelemetry.sdk.metrics import MeterProvider
from opentelemetry.sdk.metrics.view import (
    ExplicitBucketHistogramAggregation, View,
)
from opentelemetry.sdk.resources import Resource
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import (
    BatchSpanProcessor, SpanExporter, SpanExportResult,
)

FOLDER = Path(__file__).with_name("private") / "traces"
KEPT_DAYS = 14
PORT = 9464

# Everything that may be written down, and nothing else.
ALLOWED = {"route", "outcome", "tool", "verdict"}

SECONDS = [
    0.05, 0.1, 0.15, 0.2, 0.3, 0.5, 0.75, 1, 1.5, 2, 3, 4, 6, 8, 12, 20, 30, 60,
]


# --------------------------------------------------
# WHERE THE NUMBERS GO
# --------------------------------------------------

class FileExporter(SpanExporter):
    """One line of JSON for each stage, in one file a day."""

    def __init__(self, folder=FOLDER):
        self._folder = folder

    def export(self, spans):
        try:
            self._folder.mkdir(parents=True, exist_ok=True)
            path = self._folder / f"{date.today().isoformat()}.jsonl"

            if not path.exists():
                self._forget_old()

            with open(path, "a", encoding="utf-8") as file:
                for span in spans:
                    file.write(json.dumps(as_line(span)) + "\n")

        except OSError as error:
            print(f"Timings were not saved: {type(error).__name__}")
            return SpanExportResult.FAILURE

        return SpanExportResult.SUCCESS

    def _forget_old(self):
        oldest = (date.today() - timedelta(days=KEPT_DAYS)).isoformat()

        for path in self._folder.glob("????-??-??.jsonl"):
            if path.stem < oldest:
                path.unlink(missing_ok=True)


def as_line(span):
    line = {
        "command": f"{span.context.trace_id:032x}",
        "stage": span.name,
        "at": datetime.fromtimestamp(
            span.start_time / 1e9, timezone.utc).isoformat(timespec="milliseconds"),
        "ms": round((span.end_time - span.start_time) / 1e6),
    }
    line.update(
        (key, value) for key, value in (span.attributes or {}).items()
        if key in ALLOWED
    )

    return line


class Telemetry:
    """The stopwatch. [exporter] and [reader] can be others in tests."""

    def __init__(self, exporter=None, reader=None):
        resource = Resource.create({"service.name": "jarvis-laptop"})

        if reader is None:
            from opentelemetry.exporter.prometheus import PrometheusMetricReader
            reader = PrometheusMetricReader()

        self._spans = TracerProvider(resource=resource)
        self._spans.add_span_processor(
            BatchSpanProcessor(exporter or FileExporter()))
        self._tracer = self._spans.get_tracer("jarvis")
        self._meters = MeterProvider(
            [reader], resource,
            views=[View(
                instrument_name="*_seconds",
                aggregation=ExplicitBucketHistogramAggregation(SECONDS),
            )],
        )
        meter = self._meters.get_meter("jarvis")

        self._stage = meter.create_histogram("jarvis_stage_seconds")
        self._reply = meter.create_histogram("jarvis_reply_seconds")
        self._commands = meter.create_counter("jarvis_commands")
        self._voices = meter.create_counter("jarvis_voice_checks")
        self._tools = meter.create_counter("jarvis_tools")
        self._wakes = meter.create_counter("jarvis_wake_words")

        self._lock = threading.RLock()
        self._command = None
        self._heard_at = None

    # A command starts when JARVIS listens and ends when it has answered.

    def begin(self):
        with self._lock:
            if self._command is None:
                self._command = self._tracer.start_span("command")
                self._heard_at = None

    def end(self):
        with self._lock:
            command, self._command = self._command, None
            self._heard_at = None

        if command:
            command.end()

    def stage(self, name, function, **attributes):
        """[function] with a stopwatch around it."""

        @functools.wraps(function)
        def timed(*args, **more):
            # Never the error itself: its text may hold what was said.
            parent = self._command
            span = self._tracer.start_span(
                name, attributes=attributes,
                context=trace.set_span_in_context(parent) if parent else None)
            started = time.perf_counter()
            outcome = "error"

            try:
                result = function(*args, **more)
                outcome = "ok"
                return result
            finally:
                span.set_attribute("outcome", outcome)
                span.end()
                self._stage.record(
                    time.perf_counter() - started, {"stage": name, **attributes})

        return timed

    def heard(self):
        """The user finished speaking."""

        self._heard_at = time.perf_counter()

    def answers(self):
        """JARVIS starts to speak. Only the first time counts."""

        with self._lock:
            heard_at, self._heard_at = self._heard_at, None

        if heard_at is not None:
            self._reply.record(time.perf_counter() - heard_at)

    def went(self, route, worked):
        self._commands.add(
            1, {"route": route, "outcome": "ok" if worked else "failed"})

        if self._command:
            self._command.set_attribute("route", route)
            self._command.set_attribute("outcome", "ok" if worked else "failed")

    def voice(self, verdict):
        self._voices.add(1, {"verdict": verdict})

    def tool(self, name):
        self._tools.add(1, {"tool": name})

    def woke(self):
        self._wakes.add(1)

    def close(self):
        self._spans.shutdown()
        self._meters.shutdown()


# --------------------------------------------------
# AROUND THE ASSISTANT
# --------------------------------------------------

def attach(assistant, telemetry):
    """Puts the stopwatch around the assistant's functions."""

    speaking, control = assistant.speaking, assistant.system_control

    def after(function, then):
        @functools.wraps(function)
        def run(*args, **more):
            result = function(*args, **more)
            then(result, *args)
            return result
        return run

    def before(function, first):
        @functools.wraps(function)
        def run(*args, **more):
            first()
            return function(*args, **more)
        return run

    # Hearing

    assistant.listen_for_wake_word = after(
        assistant.listen_for_wake_word,
        lambda woke: woke and telemetry.woke())

    assistant.record = after(
        telemetry.stage("listen", assistant.record),
        lambda sound: sound is not None and telemetry.heard())

    assistant.recognizer.recognize_google = telemetry.stage(
        "speech_to_text", assistant.recognizer.recognize_google)

    assistant.understand = after(
        assistant.understand,
        lambda found, *_: telemetry.voice(found[1].value))

    load_check = assistant.load_check

    def load_timed_check():
        check = load_check()

        if check:
            check.score = telemetry.stage("speaker_id", check.score)

        return check

    assistant.load_check = load_timed_check

    # Acting

    control.match_command = telemetry.stage("intent", control.match_command)

    for name, tool in list(control.TOOLS.items()):
        control.TOOLS[name] = before(
            telemetry.stage("execution", tool, tool=name),
            functools.partial(telemetry.tool, name))

    assistant.ask_jarvis = telemetry.stage("language_model", assistant.ask_jarvis)
    assistant.run_on_phone = telemetry.stage("phone", assistant.run_on_phone)

    # Speaking

    speaking.sound_of = telemetry.stage("text_to_speech", speaking.sound_of)
    speaking.play = before(speaking.play, telemetry.answers)
    assistant.speak_alone = before(assistant.speak_alone, telemetry.answers)

    # The whole command

    assistant.learning.record = after(
        assistant.learning.record,
        lambda _, place, words, ok, *__: telemetry.went(place, ok))

    hear, process = assistant.hear, assistant.process_command
    depth = [0]

    @functools.wraps(hear)
    def timed_hear(*args, **more):
        if not depth[0]:
            # A yes in a voice that was not sure enough led to nothing.
            telemetry.end()

        telemetry.begin()
        heard = None

        try:
            heard = hear(*args, **more)
            return heard
        finally:
            # An answer that the phone waits for belongs to a running command.
            if heard is None and not depth[0]:
                telemetry.end()

    @functools.wraps(process)
    def timed_process(*args, **more):
        depth[0] += 1

        try:
            return process(*args, **more)
        finally:
            depth[0] -= 1

            if not depth[0]:
                telemetry.end()

    assistant.hear = timed_hear
    assistant.process_command = timed_process


# --------------------------------------------------
# REPORT
# --------------------------------------------------

def percentile(values, part):
    """The nearest measured value, so that no number is made up."""

    ordered = sorted(values)

    return ordered[max(0, -(-len(ordered) * part // 100) - 1)]


def read(folder=FOLDER, days=7):
    oldest = (date.today() - timedelta(days=days - 1)).isoformat()

    for path in sorted(folder.glob("????-??-??.jsonl")):
        if path.stem < oldest:
            continue

        for line in path.read_text(encoding="utf-8").splitlines():
            try:
                yield json.loads(line)
            except ValueError:
                pass  # The last line of a run that was cut off.


def report(lines):
    stages, routes = defaultdict(list), defaultdict(list)

    for line in lines:
        if line["stage"] != "command":
            stages[line["stage"]].append(line["ms"])
        elif "route" in line:
            routes[line["route"]].append(line["outcome"] == "ok")

    if not stages:
        return "No timings yet. Start JARVIS with: python -m voice.tracing"

    text = [f"{'Stage':<16}{'Times':>7}{'Typical':>10}{'Slow (p95)':>12}"]

    for name, times in sorted(stages.items()):
        text.append(
            f"{name:<16}{len(times):>7}"
            f"{percentile(times, 50) / 1000:>8.2f} s"
            f"{percentile(times, 95) / 1000:>10.2f} s")

    text += ["", f"{'Handled by':<16}{'Times':>7}{'Worked':>10}"]

    for name, worked in sorted(routes.items()):
        text.append(
            f"{name:<16}{len(worked):>7}{sum(worked) / len(worked):>10.0%}")

    return "\n".join(text)


# --------------------------------------------------
# START
# --------------------------------------------------

def main():
    if sys.argv[1:] == ["report"]:
        print(report(read()))
        return

    if sys.argv[1:]:
        raise SystemExit(__doc__)

    from prometheus_client import start_http_server

    from voice import assistant

    telemetry = Telemetry()

    try:
        # Only for programs on this laptop.
        start_http_server(PORT, addr="127.0.0.1")
    except OSError:
        print(f"Port {PORT} is taken, so Prometheus sees nothing.")

    attach(assistant, telemetry)

    try:
        assistant.main()
    finally:
        telemetry.close()


if __name__ == "__main__":
    main()
