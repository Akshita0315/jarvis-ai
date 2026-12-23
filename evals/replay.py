"""Replays commands and checks what JARVIS on the laptop would do with them.

    python -m evals.replay text     the words as they are (also run by GitHub)
    python -m evals.replay voice    spoken by Windows, then recognized by Google
    python -m evals.replay mine     your own recordings, see evals/recordings.py

Nothing is opened, sent or deleted: the last step is only written down. The
result is compared with evals/baseline.json, and a worse one ends with exit code
1. Add --save to make this result the new baseline.
"""

import argparse
import json
import re
import sys
import tempfile
import time
from contextlib import ExitStack
from pathlib import Path
from unittest import mock

import numpy as np

from voice import assistant, system_control

HERE = Path(__file__).parent
COMMANDS = HERE / "commands.json"
BASELINE = HERE / "baseline.json"

# How much worse a result may be before it counts. Recognition varies a little.
MAY_DROP = {"text": 0.0, "voice": 0.05, "mine": 0.05}


# --------------------------------------------------
# WHAT JARVIS WOULD DO
# --------------------------------------------------

class Rehearsal:
    """The real assistant, with nothing behind it."""

    def __enter__(self):
        self._stack = ExitStack()
        folder = Path(self._stack.enter_context(tempfile.TemporaryDirectory()))
        self.did = None

        def tool(name):
            def run(**arguments):
                self.did = ["laptop", name, arguments]
                return "Done."
            return run

        def ask(words):
            self.did = ["chat", None, words]
            return "An answer.", True

        def phone(words, follow_up=False):
            self.did = ["phone", None, words]

        for owner, name, value in (
            (system_control, "TOOLS", {name: tool(name) for name in system_control.TOOLS}),
            (system_control, "PENDING_ACTION", None),
            (assistant, "SESSION_FILE", folder / "conversation.txt"),
            (assistant, "PHONE", mock.Mock(is_scrolling=False)),
            (assistant, "TALKING_TO_PHONE", False),
            (assistant, "UNANSWERED", None),
            (assistant, "CUT_IN", False),
            (assistant, "speak", lambda *_, **__: False),
            (assistant, "speak_whole", lambda *_: False),
            (assistant, "ask_jarvis", ask),
            (assistant, "wait_for", lambda work: work()),
            (assistant, "run_on_phone", phone),
            (assistant.learning, "record", lambda *_: None),
        ):
            self._stack.enter_context(mock.patch.object(owner, name, value))

        return self

    def __exit__(self, *problem):
        return self._stack.__exit__(*problem)

    def of(self, words):
        """[where, tool, arguments] for the words, as in commands.json."""

        self.did = ["none", None, None]
        assistant.TALKING_TO_PHONE = False
        assistant.UNANSWERED = None
        assistant.process_command(words)

        return self.did


# --------------------------------------------------
# NUMBERS
# --------------------------------------------------

def plain(text):
    """The words. "7:00 a.m." and "7 am" are the same."""

    text = re.sub(r"\b([ap])\.m\b\.?", r"\1m", text.lower())
    text = re.sub(r"\b(\d{1,2}):00\b", r"\1", text)

    return re.findall(r"\w+", text)


def same(one, other):
    """Speech has no capitals and no full stops, so they do not count."""

    if isinstance(one, str) and isinstance(other, str):
        return plain(one) == plain(other)
    if isinstance(one, dict) and isinstance(other, dict):
        return one.keys() == other.keys() and all(
            same(one[key], other[key]) for key in one)
    if isinstance(one, list) and isinstance(other, list):
        return len(one) == len(other) and all(map(same, one, other))

    return one == other


def word_errors(said, heard):
    """How many words must be changed, added or removed."""

    said, heard = plain(said), plain(heard)
    row = list(range(len(heard) + 1))

    for i, word in enumerate(said, 1):
        above, row[0] = row[0], i
        for j, other in enumerate(heard, 1):
            above, row[j] = row[j], min(
                row[j] + 1, row[j - 1] + 1, above + (word != other))

    return row[-1]


def summary(results):
    words = sum(len(plain(r["said"])) for r in results)

    return {
        "commands": len(results),
        "intent_accuracy": round(
            sum(r["is_right"] for r in results) / len(results), 3),
        "word_error_rate": round(
            sum(word_errors(r["said"], r["heard"]) for r in results) / words, 3),
    }


def is_worse(result, baseline, may_drop):
    return (
        result["intent_accuracy"] < baseline["intent_accuracy"] - may_drop
        or result["word_error_rate"] > baseline["word_error_rate"] + may_drop
    )


# --------------------------------------------------
# WHERE THE WORDS COME FROM
# --------------------------------------------------

def load_commands():
    return json.loads(COMMANDS.read_text(encoding="utf-8"))["commands"]


def spoken(say):
    """Windows says it, followed by the pause that JARVIS waits for.

    Without a pause, Google drops the last word of every third command.
    """

    return np.concatenate([
        assistant.speaking.sound_of(say),
        np.zeros(round(0.3 * assistant.SAMPLE_RATE), np.int16),
    ])


def recognize(sound):
    """Google's words, as on a normal day, and how long they took."""

    started = time.perf_counter()

    # The voice check would drop Windows' own voice, which is no user's.
    with mock.patch.object(assistant, "VOICE_CHECK", None):
        _, _, heard = assistant.understand(sound)

    return heard, time.perf_counter() - started


def replay(mode):
    if mode == "mine":
        from evals import recordings

        sounds = {
            one["say"]: one["sound"] for one in recordings.load("me")}
        commands = [c for c in load_commands() if c[0] in sounds]

        if not commands:
            raise SystemExit(
                "There are no recordings yet. Make some with: "
                "python -m evals.recordings add")
    else:
        commands = load_commands()

    results = []

    with Rehearsal() as rehearsal:
        for say, *expected in commands:
            seconds = 0.0
            heard = say

            if mode == "voice":
                heard, seconds = recognize(spoken(say))
            elif mode == "mine":
                heard, seconds = recognize(sounds[say])

            did = rehearsal.of(heard) if heard else ["none", None, None]
            results.append({
                "said": say, "heard": heard, "expected": expected, "did": did,
                "is_right": same(did, expected), "seconds": round(seconds, 2),
            })

    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("mode", choices=list(MAY_DROP))
    parser.add_argument("--save", action="store_true")
    options = parser.parse_args()

    if options.mode == "mine":
        from evals import recordings
        print(recordings.voice_report() + "\n")

    with mock.patch.object(assistant, "print", lambda *_: None, create=True):
        results = replay(options.mode)

    for one in results:
        if not one["is_right"]:
            print(f"WRONG  {one['said']!r}, heard {one['heard']!r}\n"
                  f"       did {one['did']}, expected {one['expected']}")

    result = summary(results)
    print(f"\n{result['commands']} commands. Right: "
          f"{result['intent_accuracy']:.1%}. "
          f"Word error rate: {result['word_error_rate']:.1%}.")

    if options.mode != "text":
        times = sorted(one["seconds"] for one in results)
        print(f"Recognition: typically {times[len(times) // 2]:.2f} s, "
              f"at most {times[-1]:.2f} s.")

    # The numbers of your own voice stay on this laptop.
    path = BASELINE
    if options.mode == "mine":
        path = recordings.FOLDER / "baseline.json"

    saved = json.loads(path.read_text("utf-8")) if path.exists() else {}
    before = saved.get(options.mode)

    if options.save:
        saved[options.mode] = result
        path.write_text(json.dumps(saved, indent=2) + "\n", encoding="utf-8")
        print("Saved as the new baseline.")
    elif before is None:
        print("There is no baseline yet. Add --save to make this one.")
    elif is_worse(result, before, MAY_DROP[options.mode]):
        print(f"WORSE than the baseline: {before}")
        sys.exit(1)
    else:
        print("Not worse than the baseline.")


if __name__ == "__main__":
    main()
