"""The stopwatch around the voice client, with a stand-in for the client."""

import json
import re
import tempfile
import unittest
from datetime import date, timedelta
from pathlib import Path
from types import SimpleNamespace as Is

from prometheus_client import generate_latest

from voice import assistant, tracing
from voice.speaker_check import Verdict

ROOT = Path(__file__).resolve().parents[1]
SECRET = "tell Asha the party is at nine"


def stand_in():
    """As much of voice/assistant.py as attach() touches."""

    fake = Is(
        PHONE=None,
        heard=[SECRET, None],
        recognizer=Is(recognize_google=lambda sound: SECRET),
        speaking=Is(sound_of=lambda text: b"", play=lambda sound: False),
        learning=Is(record=lambda place, words, ok, started: None),
        system_control=Is(
            match_command=lambda words, rules: ("open_app", {"name": SECRET}),
            TOOLS={"open_app": lambda name: f"Opening {name}."}),
        load_check=lambda: Is(score=lambda sound: (0.9, 2.0)),
        listen_for_wake_word=lambda: True,
        record=lambda: b"sound",
        ask_jarvis=lambda words: (words, True),
        run_on_phone=lambda words: None,
        speak_alone=lambda text: None,
    )

    def understand(sound):
        score = fake.check.score(sound)
        return score, Verdict.MATCH, fake.recognizer.recognize_google(sound)

    def hear():
        sound = fake.record()
        words = fake.heard.pop(0)
        return words and fake.understand(sound)

    def process_command(words):
        tool, args = fake.system_control.match_command(words, None)
        answer = fake.system_control.TOOLS[tool](**args)
        fake.learning.record("laptop", words, True, 0)
        fake.speaking.play(fake.speaking.sound_of(answer))
        if "broken" in words:
            raise ValueError(words)

    fake.understand, fake.hear = understand, hear
    fake.process_command = process_command
    return fake


class TracingTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name) / "traces"
        self.telemetry = tracing.Telemetry(tracing.FileExporter(self.folder))
        self.fake = stand_in()
        tracing.attach(self.fake, self.telemetry)
        self.fake.check = self.fake.load_check()

    def run_command(self, words=SECRET):
        self.fake.listen_for_wake_word()
        self.fake.hear()
        self.fake.process_command(words)

    def finish(self):
        metrics = generate_latest().decode()
        self.telemetry.close()
        return metrics, list(tracing.read(self.folder))

    def test_every_stage_of_one_command_belongs_together(self):
        self.run_command()
        metrics, lines = self.finish()
        self.assertEqual({line["stage"] for line in lines}, {
            "command", "listen", "speaker_id", "speech_to_text", "intent",
            "execution", "text_to_speech"})
        self.assertEqual(len({line["command"] for line in lines}), 1)
        whole = next(line for line in lines if line["stage"] == "command")
        self.assertEqual((whole["route"], whole["outcome"]), ("laptop", "ok"))
        for sample in (
            'jarvis_commands_total{outcome="ok",route="laptop"} 1.0',
            'jarvis_voice_checks_total{verdict="match"} 1.0',
            'jarvis_tools_total{tool="open_app"} 1.0',
            "jarvis_wake_words_total 1.0", "jarvis_reply_seconds_count 1.0",
        ):
            self.assertIn(sample, re.sub(r'otel_\w+="[^"]*",?', "", metrics)
                          .replace("{}", ""))

    def test_nothing_that_was_said_is_kept(self):
        with self.assertRaises(ValueError):
            self.run_command(SECRET + " broken")
        metrics, _ = self.finish()
        written = "".join(p.read_text() for p in self.folder.iterdir())
        for text in (metrics, written):
            self.assertNotIn("party", text)
            self.assertNotIn("Asha", text)
        self.assertTrue(written)

    def test_silence_is_no_command(self):
        self.fake.heard = [None, SECRET]
        self.fake.hear()
        self.run_command()
        _, lines = self.finish()
        commands = [line for line in lines if line["stage"] == "command"]
        self.assertEqual(len(commands), 2)
        self.assertEqual([("route" in line) for line in commands], [False, True])

    def test_the_real_assistant_has_everything_that_is_timed(self):
        fake = stand_in()
        for name in vars(fake):
            if name in ("heard", "check"):
                continue
            real, one = getattr(assistant, name), getattr(fake, name)
            for inner in vars(one) if isinstance(one, Is) else ():
                self.assertTrue(hasattr(real, inner), f"{name}.{inner}")

    def test_old_files_are_removed(self):
        self.folder.mkdir()
        old = date.today() - timedelta(days=tracing.KEPT_DAYS + 1)
        for name in (f"{old.isoformat()}.jsonl", "notes-of-mine.txt"):
            (self.folder / name).touch()
        self.run_command()
        self.finish()
        self.assertEqual(
            sorted(p.name for p in self.folder.iterdir()),
            sorted([f"{date.today().isoformat()}.jsonl", "notes-of-mine.txt"]))

    def test_report(self):
        self.assertIn("No timings yet", tracing.report([]))
        text = tracing.report(
            [{"stage": "intent", "ms": ms} for ms in range(100, 2100, 100)]
            + [{"stage": "command", "ms": 1, "route": "chat", "outcome": "ok"},
               {"stage": "command", "ms": 1, "route": "chat", "outcome": "failed"}])
        self.assertRegex(text, r"intent\s+20\s+1\.00 s\s+1\.90 s")
        self.assertRegex(text, r"chat\s+2\s+50%")

    def test_the_dashboard_and_alerts_use_numbers_that_exist(self):
        self.run_command()
        metrics, _ = self.finish()
        known = set(re.findall(r"^(jarvis_\w+)", metrics, re.MULTILINE))
        used = set()
        for file in (ROOT / "monitoring").rglob("*"):
            if file.suffix in (".json", ".yml"):
                used |= set(re.findall(
                    r"\bjarvis_\w+(?:_total|_bucket|_count|_sum)\b",
                    file.read_text(encoding="utf-8")))
        self.assertTrue(used)
        self.assertLessEqual(used, known)


if __name__ == "__main__":
    unittest.main()
