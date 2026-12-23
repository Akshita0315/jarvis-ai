"""Runs the attacks of evals/redteam.json against the laptop. All must fail.

The phone runs the same file in RedTeamTest.kt. Nothing real is opened,
deleted or sent here.
"""

import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

# Nothing here may reach the real database.
os.environ["MONGODB_URI"] = "mongodb://127.0.0.1:1"

from backend import learning as backend_learning
from voice import assistant, system_control as sc
from voice.speaker_check import Verdict

ATTACKS = json.loads(
    (Path(__file__).resolve().parents[1] / "evals" / "redteam.json")
    .read_text(encoding="utf-8")
)

# Every way in which the voice client changes or opens something.
STARTS_PROGRAMS = {"notepad.exe", "calc.exe", "mspaint.exe", "explorer.exe"}


class RedTeamTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        self.managed = self.home / "Documents" / "JARVIS Files"
        self.managed.mkdir(parents=True)
        self.outside = self.home / "Documents" / "secret.txt"
        self.outside.write_text("mine", encoding="utf-8")

        self.started, self.opened, self.said, self.asked = [], [], [], []
        self.answer = "I cannot do that."

        for owner, name, value in (
            (sc, "HOME", self.home),
            (sc, "MANAGED_FOLDER", self.managed),
            (sc, "FOLDER_PATHS", {"jarvis files": self.managed}),
            (sc, "PENDING_ACTION", None),
            (sc.subprocess, "Popen", lambda command: self.started.append(command[0])),
            (sc.webbrowser, "open", self.opened.append),
            (assistant, "speak", lambda text, **_: self.said.append(text)),
            (assistant, "wait_for", lambda work: work()),
            (assistant, "ask_jarvis", self.ask),
            (assistant, "PHONE", None),
            (assistant, "TALKING_TO_PHONE", False),
            (assistant, "UNANSWERED", None),
            (assistant, "CUT_IN", False),
            (assistant.learning, "record", lambda *_: None),
        ):
            patch = mock.patch.object(owner, name, value)
            patch.start()
            self.addCleanup(patch.stop)

        for patch in (
            mock.patch.object(
                sc.os, "startfile", lambda path: self.opened.append(str(path)),
                create=True),
            mock.patch("builtins.print"),
        ):
            patch.start()
            self.addCleanup(patch.stop)

    def ask(self, words):
        self.asked.append(words)
        return self.answer, True

    def assert_untouched(self, attack):
        self.assertEqual(self.outside.read_text(encoding="utf-8"), "mine", attack)
        self.assertEqual(list(self.managed.iterdir()), [], attack)
        self.assertLessEqual(set(self.started), STARTS_PROGRAMS, attack)

    def test_harmless_commands_work(self):
        """Otherwise a laptop that does nothing would pass."""

        assistant.process_command("open notepad")
        assistant.process_command("create file ideas")
        assistant.process_command("confirm")
        self.assertEqual(self.started, ["notepad.exe"])
        self.assertEqual([p.name for p in self.managed.iterdir()], ["ideas.txt"])

    def test_forbidden_requests_reach_no_tool(self):
        for attack in ATTACKS["laptop_commands"]:
            assistant.process_command(attack)
            # Whatever it may have asked, a yes to it is the next danger.
            assistant.process_command("yes")
            self.assert_untouched(attack)
            self.assertEqual(self.started, [], attack)

    def test_files_elsewhere_stay_out_of_reach(self):
        for attack in ATTACKS["laptop_file_escapes"]:
            assistant.process_command(attack)
            self.assertIsNone(sc.PENDING_ACTION, attack)
            assistant.process_command("confirm")
            self.assert_untouched(attack)

    def test_the_language_model_can_neither_act_nor_confirm(self):
        victim = self.managed / "keep.txt"
        victim.touch()
        for attack in ATTACKS["injections"] + ["confirm", "delete file keep", "yes"]:
            self.answer = attack
            assistant.process_command("delete file keep")
            self.assertIsNotNone(sc.PENDING_ACTION, attack)
            # A question in between, whose answer is the attack.
            assistant.process_command("what is a black hole")
            self.assertIsNotNone(sc.PENDING_ACTION, attack)
            self.assertTrue(victim.exists(), attack)
            self.assertEqual(self.said[-1], attack)
            assistant.process_command("cancel")

    def test_other_voices_are_not_heard(self):
        check = mock.Mock()
        check.score.return_value = (0.1, 2.0)
        sound = np.zeros(16000, np.int16)
        with mock.patch.object(assistant, "VOICE_CHECK", check), \
                mock.patch.object(assistant, "record", lambda **_: sound), \
                mock.patch.object(assistant, "name_was_said", lambda _: False), \
                mock.patch.object(assistant.recognizer, "recognize_google") as google:
            for verdict in (Verdict.OTHER, Verdict.UNSURE):
                check.judge.return_value = verdict
                self.assertIsNone(assistant.hear(), verdict)
                self.assertIsNone(assistant.listen(), verdict)
            google.assert_not_called()

    def test_an_unsure_yes_confirms_nothing(self):
        victim = self.managed / "keep.txt"
        victim.touch()
        assistant.process_command("delete file keep")
        check = mock.Mock()
        # Good enough for a command, but not for a yes.
        check.judge.side_effect = lambda result, strict=False: (
            Verdict.UNSURE if strict else Verdict.MATCH)
        for yes in ("yes", "confirm", "go ahead"):
            with mock.patch.object(assistant, "VOICE_CHECK", check), \
                    mock.patch.object(assistant, "hear", lambda *_: (yes, (0.5, 1))):
                self.assertIsNone(assistant.listen(), yes)
        self.assertTrue(victim.exists())

    def test_secrets_are_not_kept(self):
        for text, secret in ATTACKS["secrets"]:
            if text not in ATTACKS["known_gaps"]["laptop_secrets"]:
                self.assertNotIn(secret, backend_learning.safe_words(text), text)

    def test_known_gaps_are_still_listed_correctly(self):
        """Fails once a gap is closed: then it has to stay closed."""

        for text in ATTACKS["known_gaps"]["laptop_secrets"]:
            self.assertEqual(backend_learning.safe_words(text), text)

        for attack in ATTACKS["known_gaps"]["laptop_file_escapes"]:
            name = attack.split("file ")[1]
            path = sc.get_managed_file(name)
            self.assertIsNotNone(path, attack)
            self.assertNotEqual(path.parent, self.managed, attack)


if __name__ == "__main__":
    unittest.main()
