"""Speaks, and notices when the user talks over it.

JARVIS makes its voice with Windows and plays it itself, so it knows what the
microphone should pick up from the speaker. Something clearly louder than that
is somebody talking. This only notices a voice: what was said while JARVIS
spoke is never recognized, because its own words could become a command.
"""

import queue
from collections import deque

import numpy as np

SAMPLE_RATE = 16000

# 80 ms, as the wake word model takes it.
FRAME = 1280


# --------------------------------------------------
# TEXT TO SOUND
# --------------------------------------------------

class Interrupted(Exception):
    """The user cut in, so what was going on is given up."""


def sound_of(text):
    """The text in Windows' own voice, as 16-bit samples. Nothing is saved."""

    import comtypes.client

    voice = comtypes.client.CreateObject("SAPI.SpVoice")
    memory = comtypes.client.CreateObject("SAPI.SpMemoryStream")
    memory.Format.Type = 18  # 16 kHz, 16 bit, mono
    voice.AudioOutputStream = memory
    voice.Rate = 1
    # 16: the text is not XML, whatever it contains.
    voice.Speak(text, 16)

    return without_silence(
        np.frombuffer(bytes(memory.GetData()), dtype=np.int16))


def without_silence(sound):
    """Windows adds 0.7 seconds of silence at the end, before JARVIS could
    listen again. A tenth of a second stays on both sides."""

    loud = np.flatnonzero(np.abs(sound.astype(np.int32)) > 50)

    if not len(loud):
        return sound

    spare = SAMPLE_RATE // 10

    return sound[max(0, loud[0] - spare):loud[-1] + spare]


# --------------------------------------------------
# IS SOMEBODY TALKING?
# --------------------------------------------------

def level(frame):
    return float(np.sqrt(np.mean(np.asarray(frame, dtype=np.float64) ** 2)))


_EDGES = np.array([200, 400, 700, 1200, 2000, 3200, 5000])
_BINS = (_EDGES * FRAME / SAMPLE_RATE).astype(int)
_WINDOW = np.hanning(FRAME)


def bands(frame):
    """How strong the sound is in each part of the range of speech."""

    frame = np.asarray(frame, dtype=np.float64).reshape(-1)
    power = np.abs(np.fft.rfft(frame * _WINDOW)) ** 2 / FRAME

    return np.add.reduceat(power, _BINS)[:-1] / np.diff(_BINS)


class EchoCanceller:
    """Takes what JARVIS plays out of what the microphone hears.

    A partitioned frequency-domain Kalman filter (Enzner and Vary, 2006). It
    learns the way from the speaker to the microphone, up to half a second
    late, and goes on doing so while somebody talks.
    """

    BLOCK = 320
    PARTS = 26
    STAYS = 0.9995

    def __init__(self):
        bins = self.BLOCK + 1
        self._way = np.zeros((self.PARTS, bins), dtype=complex)
        self._unsure = np.ones((self.PARTS, bins))
        self._played = np.zeros((self.PARTS, bins), dtype=complex)
        self._before = np.zeros(self.BLOCK)
        self._rest = np.full(bins, 1e-3)

    def __call__(self, heard, played):
        """(what is left, the echo that was taken out), for whole blocks."""

        size = self.BLOCK
        heard = np.asarray(heard, dtype=np.float64).reshape(-1) / 32768
        played = np.asarray(played, dtype=np.float64).reshape(-1) / 32768
        echoes = [
            self._block(heard[at:at + size], played[at:at + size])
            for at in range(0, len(heard), size)
        ]
        echo = np.concatenate(echoes)

        return (heard - echo) * 32768, echo * 32768

    def _block(self, heard, played):
        size = self.BLOCK
        self._played = np.roll(self._played, 1, axis=0)
        self._played[0] = np.fft.rfft(np.concatenate([self._before, played]))
        self._before = played

        echo = np.fft.irfft(np.sum(self._played * self._way, axis=0))[size:]
        left = np.fft.rfft(np.concatenate([np.zeros(size), heard - echo]))
        self._rest = 0.6 * self._rest + 0.4 * np.abs(left) ** 2

        power = np.abs(self._played) ** 2
        step = self._unsure / (
            np.sum(power * self._unsure, axis=0) + 2 * self._rest + 1e-9
        )
        change = np.fft.irfft(step * np.conj(self._played) * left, axis=1)
        change[:, size:] = 0
        self._way += np.fft.rfft(change, axis=1)
        self._unsure = (
            self.STAYS ** 2 * (1 - 0.5 * step * power) * self._unsure
            + (1 - self.STAYS ** 2) * np.abs(self._way) ** 2
        )

        return echo


class CutIn:
    """Notices a voice in what is left of the sound without the echo.

    One for each time JARVIS speaks. The numbers were measured on simulated
    rooms, see tests/test_speaking.py. Measure again before changing them.
    """

    # Frames of its own voice that it needs first.
    LEARNING = 8
    REMEMBERED = 40
    LOUDER = 8.0
    PERHAPS = 2.5
    OVER_NOISE = 6.0
    BANDS = 3
    RECENT = 5
    ENOUGH = 3
    QUIETEST = 200.0

    def __init__(self, noise=None):
        """[noise]: frames from just before JARVIS speaks."""

        count = len(_BINS) - 1
        self._without_echo = EchoCanceller()
        self.left = np.zeros(FRAME, dtype=np.int16)
        self._echoes = deque(maxlen=self.REMEMBERED)
        self._lefts = deque(maxlen=self.REMEMBERED)
        self._recent = deque(maxlen=self.RECENT)
        self._perhaps = deque(maxlen=self.RECENT)
        self._last = deque([np.zeros(count)] * 3, maxlen=3)
        self._noise = (
            np.max([bands(frame) for frame in noise], axis=0)
            if noise else np.ones(count)
        )

    def hears(self, frame, played):
        """Takes the next frame and what was played at the same time.

        Returns "yes" when somebody talks, "perhaps" when it may only be more
        echo than usual, and otherwise None.
        """

        left, echo = self._without_echo(frame, played)
        self.left = np.clip(left, -32768, 32767).astype(np.int16)
        heard = bands(left)
        self._last.append(bands(echo))
        echo = np.max(self._last, axis=0)

        if len(self._echoes) < self.LEARNING:
            if np.any(played):
                self._echoes.append(echo)
                self._lefts.append(heard)
            return None

        # How much of the echo is usually still there. Never all of it: with
        # headphones there is no echo to learn from.
        leak = np.minimum(
            1.0, np.sum(self._lefts, axis=0) / (np.sum(self._echoes, axis=0) + 1.0)
        )
        usual = np.mean(self._echoes, axis=0)
        still_there = leak * np.maximum(echo, 0.3 * usual)
        noise = self.OVER_NOISE * self._noise
        is_loud = level(left) > self.QUIETEST

        def is_voice(louder):
            over = np.count_nonzero(heard > louder * still_there + noise)
            return bool(is_loud and over >= self.BANDS)

        self._recent.append(is_voice(self.LOUDER))
        self._perhaps.append(is_voice(self.PERHAPS))

        if not self._perhaps[-1]:
            self._echoes.append(echo)
            self._lefts.append(heard)

        if sum(self._recent) >= self.ENOUGH:
            return "yes"

        return "perhaps" if sum(self._perhaps) >= self.ENOUGH else None


class Interruption:
    """Decides, frame by frame, whether the user cuts in.

    When it is not sure, it asks for a short pause: whoever still talks when
    JARVIS is quiet is no echo.
    """

    # Frames until the room is quiet after a pause, and then to listen.
    FADES = 5
    CHECKS = 8
    MOST_PAUSES = 2

    def __init__(self, noise, name_score=None, any_voice=True):
        """name_score(frame): how much the sound is like "Hey JARVIS"."""

        self._cut_in = CutIn(noise)
        self._name_score = name_score
        self._any_voice = any_voice
        self._pauses = 0
        self._paused_for = None
        self._loud = 0
        self._quiet = max(
            CutIn.QUIETEST, 3 * max(map(level, noise), default=0.0))

    def takes(self, frame, played):
        """Returns "stop", "pause", "resume" or None."""

        voice = self._cut_in.hears(frame, played)

        if self._name_score is not None and self._name_score(
            self._cut_in.left
        ) >= 0.5:
            return "stop"

        if not self._any_voice:
            return None

        if voice == "yes":
            return "stop"

        if self._paused_for is not None:
            return self._in_pause(frame)

        if voice == "perhaps" and self._pauses < self.MOST_PAUSES:
            self._pauses += 1
            self._paused_for = 0
            self._loud = 0
            return "pause"

        return None

    def _in_pause(self, frame):
        self._paused_for += 1

        if self._paused_for > self.FADES and level(frame) > self._quiet:
            self._loud += 1

        if self._loud >= 2:
            return "stop"

        if self._paused_for >= self.FADES + self.CHECKS:
            self._paused_for = None
            return "resume"

        return None


# --------------------------------------------------
# PLAYING
# --------------------------------------------------

class Playback:
    """A sound that can be paused."""

    def __init__(self, sound):
        # Some silence at the end, so that the last word is not cut off.
        self._sound = np.concatenate([
            np.asarray(sound, dtype=np.int16),
            np.zeros(FRAME * 3, dtype=np.int16),
        ])
        self._position = 0
        self.is_playing = False

    @property
    def is_over(self):
        return self._position >= len(self._sound)

    def pause(self):
        self.is_playing = False

    def resume(self):
        # From a little earlier, so that no word is missing.
        self._position = max(0, self._position - SAMPLE_RATE // 2)
        self.is_playing = True

    def next(self, count):
        out = np.zeros(count, dtype=np.int16)

        if self.is_playing:
            part = self._sound[self._position:self._position + count]
            out[:len(part)] = part
            self._position += count

        return out


def play(sound, name_score=None, any_voice=True):
    """Plays the sound. Returns whether the user cut in.

    The microphone and the speaker run as one stream, so that what is heard
    and what is played stay in step. The sound of the microphone is only
    compared and then forgotten.
    """

    import sounddevice as sd

    playback = Playback(sound)
    frames = queue.Queue()

    def callback(heard, out, count, time, status):
        out[:, 0] = playback.next(count)
        frames.put((heard[:, 0].copy(), out[:, 0].copy()))

    with sd.Stream(
        samplerate=SAMPLE_RATE, channels=1, dtype="int16",
        blocksize=FRAME, latency="low", callback=callback,
    ):
        # The first one can still be empty.
        frames.get(timeout=5)
        noise = [frames.get(timeout=5)[0] for _ in range(2)]
        interruption = Interruption(noise, name_score, any_voice)
        playback.resume()

        while not playback.is_over:
            what = interruption.takes(*frames.get(timeout=5))

            if what == "stop":
                playback.pause()
                return True
            if what == "pause":
                playback.pause()
            elif what == "resume":
                playback.resume()

    return False


# --------------------------------------------------
# WHILE JARVIS WORKS
# --------------------------------------------------

class NameWatch:
    """Listens for "Hey JARVIS" while a command runs.

    Close it before JARVIS speaks or listens. It opens again by itself.
    """

    def __init__(self, new_name_score):
        """new_name_score() returns a function for a new recording."""

        self._new_name_score = new_name_score
        self._stream = None
        self._is_broken = False

    def heard(self):
        """Whether the user said it since the last call."""

        if self._stream is None and not self._is_broken:
            self._open()

        while not self._is_broken and not self._frames.empty():
            if self._name_score(self._frames.get()) >= 0.5:
                self.close()
                return True

        return False

    def _open(self):
        import sounddevice as sd

        frames = self._frames = queue.Queue()

        try:
            self._name_score = self._new_name_score()
            self._stream = sd.InputStream(
                samplerate=SAMPLE_RATE, channels=1, dtype="int16",
                blocksize=FRAME,
                callback=lambda heard, *_: frames.put(heard[:, 0].copy()),
            )
            self._stream.start()
        except Exception as error:
            # The command itself still works.
            print(f"Cannot listen meanwhile: {type(error).__name__}")
            self._is_broken = True

    def close(self):
        if self._stream is not None:
            self._stream.close()
            self._stream = None
