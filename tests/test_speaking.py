"""Cutting in while JARVIS speaks, in simulated rooms with real speech clips."""

import unittest
import unittest.mock
import wave
from pathlib import Path

import numpy as np

from voice import speaking
from voice.speaking import FRAME, SAMPLE_RATE, Interruption, NameWatch, Playback

CLIPS = Path(__file__).parents[1] / (
    "mobile_app/packages/jarvis_device/android/src/test/resources/wakeword")


def clip(name):
    with wave.open(str(CLIPS / f"{name}.wav")) as file:
        sound = np.frombuffer(file.readframes(file.getnframes()), dtype=np.int16)
    # The clips begin and end with two seconds of silence.
    loud = np.flatnonzero(np.abs(sound) > 200)
    sound = sound[loud[0]:loud[-1]].astype(float)
    return sound / np.sqrt(np.mean(sound[np.abs(sound) > 200] ** 2))


JARVIS = np.tile(clip("other_speech"), 4)[:SAMPLE_RATE * 8]
USER = np.tile(clip("hey_travis"), 3)


def run(echo, voice=0, starts=3.0, lasts=2.0, delay=0.2, noise=30, **more):
    """Plays JARVIS in a room. Returns when it stopped, and its pauses."""

    random = np.random.default_rng(1)
    tail = random.normal(size=1600) * np.exp(-6 * np.arange(1600) / 1600)
    tail[0] = 8
    tail /= np.sqrt(np.sum(tail ** 2))
    playback = Playback(JARVIS * 3000)
    hiss = lambda: random.normal(size=FRAME) * noise
    interruption = Interruption([hiss(), hiss()], **more)
    playback.resume()
    late = int(delay * SAMPLE_RATE)
    room = np.zeros(late + FRAME + len(tail))
    first = int(starts * SAMPLE_RATE)
    spoken = np.zeros(SAMPLE_RATE * 30)
    if voice:
        said = USER[:int(lasts * SAMPLE_RATE)] * voice
        spoken[first:first + len(said)] = said
    pauses = 0

    for at in range(0, SAMPLE_RATE * 20, FRAME):
        if playback.is_over:
            return None, pauses
        played = playback.next(FRAME)
        room[late:] += np.convolve(
            played * echo / 3000, np.append(tail, 0))
        heard = np.tanh((room[:FRAME] + spoken[at:at + FRAME]) / 20000) * 20000
        room = np.concatenate([room[FRAME:], np.zeros(FRAME)])
        what = interruption.takes(
            np.clip(heard + hiss(), -32768, 32767).astype(np.int16), played)
        if what == "stop":
            return at / SAMPLE_RATE, pauses
        if what == "pause":
            pauses += 1
            playback.pause()
        elif what == "resume":
            playback.resume()

    raise AssertionError("It never ended.")


class InterruptionTest(unittest.TestCase):
    def test_its_own_voice_never_stops_it(self):
        for echo in (0, 300, 1500, 5000):
            stopped, pauses = run(echo)
            self.assertIsNone(stopped, echo)
            self.assertLessEqual(pauses, 1, echo)

    def test_the_user_stops_it(self):
        for echo in (0, 300, 1000):
            stopped, _ = run(echo, voice=3000)
            self.assertIsNotNone(stopped, echo)
            self.assertTrue(2.9 < stopped < 4.8, (echo, stopped))

    def test_the_name_stops_it_when_no_other_voice_may(self):
        self.assertIsNone(run(300, voice=3000, any_voice=False)[0])
        scores = iter([0.0] * 10 + [0.9] * 500)
        stopped, _ = run(300, any_voice=False, name_score=lambda _: next(scores))
        self.assertAlmostEqual(stopped, 0.8)

    def test_a_pause_repeats_no_more_than_half_a_second(self):
        playback = Playback(np.arange(1, SAMPLE_RATE + 1, dtype=np.int16))
        self.assertFalse(playback.next(FRAME).any())
        playback.resume()
        for _ in range(10):
            last = playback.next(FRAME)[-1]
        playback.pause()
        self.assertFalse(playback.next(FRAME).any())
        playback.resume()
        self.assertEqual(playback.next(FRAME)[0], last - SAMPLE_RATE // 2 + 1)


class SoundTest(unittest.TestCase):
    def test_silence_around_the_words_is_cut(self):
        sound = np.concatenate([
            np.zeros(4000), np.full(8000, 900), np.zeros(3000),
            np.full(8000, -900), np.zeros(12000)]).astype(np.int16)
        self.assertEqual(
            len(speaking.without_silence(sound)), 1600 + 19000 + 1600 - 1)
        quiet = np.zeros(100, np.int16)
        self.assertEqual(len(speaking.without_silence(quiet)), 100)


class NameWatchTest(unittest.TestCase):
    def test_a_microphone_that_does_not_open_breaks_nothing(self):
        def broken():
            raise OSError

        with unittest.mock.patch("builtins.print"):
            watch = NameWatch(broken)
            self.assertFalse(watch.heard())
            self.assertFalse(watch.heard())
            watch.close()


if __name__ == "__main__":
    unittest.main()
