"""The command replay, and how recordings are kept."""

import contextlib
import io
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

from evals import recordings, replay
from voice.speaker_check import Verdict


class ReplayTest(unittest.TestCase):
    def test_commands_still_do_what_they_did(self):
        """Fails when a change makes any command worse than the baseline."""

        output = io.StringIO()
        with mock.patch("sys.argv", ["replay", "text"]), \
                contextlib.redirect_stdout(output):
            try:
                replay.main()
            except SystemExit:
                self.fail(output.getvalue())
        self.assertIn("Not worse than the baseline.", output.getvalue())

    def test_word_errors(self):
        for heard, errors in (
            ("open notepad now", 0), ("Open Notepad now.", 0), ("open note pad now", 2),
            ("open now", 1), ("", 3), ("please open notepad now", 1),
        ):
            self.assertEqual(replay.word_errors("open notepad now", heard), errors, heard)

    def test_times_can_be_written_in_two_ways(self):
        self.assertTrue(replay.same("set an alarm for 7 am", "Set an alarm for 7:00 a.m."))
        self.assertFalse(replay.same("alarm for 7 am", "alarm for 7:30 a.m."))
        self.assertFalse(replay.same("alarm for 7 am", "alarm for 7 pm"))

    def test_worse_results_are_noticed(self):
        good = {"intent_accuracy": 0.95, "word_error_rate": 0.05}
        self.assertFalse(replay.is_worse(good, good, 0))
        self.assertTrue(replay.is_worse({**good, "intent_accuracy": 0.9}, good, 0.01))
        self.assertTrue(replay.is_worse({**good, "word_error_rate": 0.1}, good, 0.01))
        self.assertFalse(replay.is_worse({**good, "word_error_rate": 0.1}, good, 0.05))


class RecordingsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        patch = mock.patch.object(recordings, "FOLDER", self.folder)
        patch.start()
        self.addCleanup(patch.stop)
        self.sound = np.arange(1600, dtype=np.int16)

    def test_recordings_are_encrypted(self):
        recordings.save("open notepad", "me", self.sound)
        data = next(self.folder.iterdir()).read_bytes()
        self.assertNotIn(b"notepad", data)
        one, = recordings.load("me")
        self.assertEqual(one["say"], "open notepad")
        np.testing.assert_array_equal(one["sound"], self.sound)
        self.assertEqual(list(recordings.load("other")), [])

    def test_they_never_reach_git(self):
        ignored = (Path(__file__).resolve().parents[1] / ".gitignore").read_text()
        self.assertIn("voice/private/", ignored.split())

    def test_mistakes_of_the_voice_check_are_counted(self):
        for say in ("a", "b"):
            recordings.save(say, "me", self.sound)
        recordings.save("a", "other", self.sound)
        check = mock.Mock()
        check.judge.side_effect = lambda score, strict: (
            Verdict.UNSURE if strict else Verdict.MATCH)
        self.assertEqual(recordings.voice_report(check).splitlines(), [
            "Your voice was refused for a command: 0 of 2.",
            "Your voice was refused for a yes: 2 of 2.",
            "Another voice was accepted for a command: 1 of 1.",
            "Another voice was accepted for a yes: 0 of 1.",
        ])


if __name__ == "__main__":
    unittest.main()
