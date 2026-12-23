"""The voice check. No microphone and no real recognition are used."""

import tempfile
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

from voice import assistant, speaker_check as sc, system_control
from voice.speaker_check import Verdict


def tone(seconds, level=3000):
    at = np.arange(int(seconds * sc.SAMPLE_RATE)) / sc.SAMPLE_RATE
    return (level * np.sin(2 * np.pi * 220 * at)).astype(np.int16)


def check(limit=0.5):
    return sc.SpeakerCheck({"vector": [1.0, 0.0], "limit": limit}, None)


class SpeakerCheckTest(unittest.TestCase):
    def test_silence_is_cut_away(self):
        audio = np.concatenate([tone(1, 5), tone(1), tone(1, 5)])
        seconds = len(sc.speech_only(audio)) / sc.SAMPLE_RATE
        self.assertAlmostEqual(seconds, 1.1, delta=0.1)
        self.assertEqual(len(sc.speech_only(np.zeros(0))), 0)

    def test_verdicts(self):
        for score, seconds, strict, verdict in [
            (0.50, 2, False, Verdict.MATCH),
            (0.45, 2, False, Verdict.UNSURE),
            (0.20, 2, False, Verdict.OTHER),
            (0.90, 0.1, False, Verdict.OTHER),
            (0.55, 2, True, Verdict.UNSURE),  # Enough for a command only.
            (0.60, 2, True, Verdict.MATCH),
            (0.90, 0.4, True, Verdict.UNSURE),  # A lone "yes" is too short.
            (0.10, 2, True, Verdict.UNSURE),
        ]:
            with self.subTest(score=score, seconds=seconds, strict=strict):
                self.assertIs(
                    check().judge((score, seconds), strict=strict), verdict)

    def test_the_limit_stays_in_its_range(self):
        same = [np.array([1.0, 0.0])] * 5
        self.assertEqual(sc.make_voiceprint(same)["limit"], sc.HIGHEST_LIMIT)
        mixed = [np.array(v) for v in ([1.0, 0.0], [0.0, 1.0], [0.6, 0.8])]
        self.assertEqual(sc.make_voiceprint(mixed)["limit"], sc.LOWEST_LIMIT)

    def test_the_voiceprint_is_encrypted_and_must_be_readable(self):
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "private" / "voiceprint.bin"
            with mock.patch.object(sc, "VOICEPRINT_FILE", file), \
                    mock.patch.object(sc, "SpeakerModel"):
                self.assertIsNone(sc.load_check())
                sc.save_voiceprint({"vector": [1.0, 0.0], "limit": 0.45})
                self.assertNotIn(b"vector", file.read_bytes())
                self.assertEqual(sc.load_check().limit, 0.45)

                # Never falls back to listening to everyone.
                file.write_bytes(b"damaged")
                with self.assertRaises(sc.VoiceCheckError):
                    sc.load_check()


class ListenTest(unittest.TestCase):
    def setUp(self):
        self.checker = mock.Mock(wraps=check())
        self.said = []
        self.google = mock.Mock(return_value="open notepad")
        for patch in (
            mock.patch.object(assistant, "VOICE_CHECK", self.checker),
            mock.patch.object(assistant, "record", lambda early: tone(1)),
            mock.patch.object(assistant, "speak", self.said.append),
            mock.patch.object(
                assistant.recognizer, "recognize_google", self.google),
            mock.patch.object(system_control, "PENDING_ACTION", None),
            mock.patch("builtins.print"),
        ):
            patch.start()
        self.addCleanup(mock.patch.stopall)

    def hear(self, score):
        self.checker.score = lambda audio: (score, 1.5)
        return assistant.listen()

    def test_only_the_user_is_heard_and_sent_to_google(self):
        self.assertIsNone(self.hear(0.1))
        self.assertEqual(self.said, [])
        self.assertIsNone(self.hear(0.45))
        self.assertEqual(len(self.said), 1)
        self.google.assert_not_called()
        self.assertEqual(self.hear(0.7), "open notepad")

    def test_a_risky_yes_needs_a_closer_match(self):
        self.google.return_value = "yes"
        self.assertEqual(self.hear(0.52), "yes")
        system_control.PENDING_ACTION = {"type": "delete"}
        self.assertIsNone(self.hear(0.52))
        self.assertIn("yes, confirm", self.said[-1])
        self.assertEqual(self.hear(0.7), "yes")

    def test_everyone_is_heard_until_a_voice_is_learned(self):
        with mock.patch.object(assistant, "VOICE_CHECK", None):
            self.assertEqual(assistant.listen(), "open notepad")


if __name__ == "__main__":
    unittest.main()
