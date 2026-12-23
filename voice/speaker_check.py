"""Decides whether a recording is the user's voice, offline.

Commands: python -m voice.speaker_check learn | test | forget | download

The voiceprint holds numbers and no sound. Windows encrypts it for this
Windows account. A good recording of the user can still fool this check, so it
never replaces asking before something risky.
"""

import ctypes
import hashlib
import json
import sys
import urllib.request

from ctypes import wintypes
from enum import Enum
from pathlib import Path

import numpy as np

SAMPLE_RATE = 16000

# WeSpeaker ResNet34-LM (VoxCeleb), CC BY 4.0, as packaged by sherpa-onnx.
MODEL_FILE = Path(__file__).with_name("models") / "speaker.onnx"
MODEL_URL = (
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/"
    "speaker-recongition-models/wespeaker_en_voxceleb_resnet34_LM.onnx"
)
MODEL_SHA256 = (
    "ce2c5db3fb2c438f1d58de35577c951bc27ea0d41ef74968de4a480a1a59e39b"
)
VOICEPRINT_FILE = Path(__file__).with_name("private") / "voiceprint.bin"

# Similarity runs from -1 to 1. The limit is set from the user's own
# recordings, but always stays in this range.
LOWEST_LIMIT = 0.40
HIGHEST_LIMIT = 0.55
STRICTER_BY = 0.08
UNSURE_WITHIN = 0.12

# A lone "yes" is too short to recognise anyone by.
SHORTEST_COMMAND = 0.3
SHORTEST_YES = 0.6
SHORTEST_LESSON = 0.8

SENTENCES = [
    "Hey Jarvis, what is the weather like today?",
    "Open WhatsApp on my phone and read my new messages.",
    "Set an alarm for half past six tomorrow morning.",
    "Search for the best places to eat near the station.",
    "Turn the volume down and play the next song.",
    "Send a message to my friend saying I will be late.",
    "Remind me to call the bank at three in the afternoon.",
    "What is on my calendar for the rest of this week?",
    "Open my downloads folder.",
    "Yes, confirm, go ahead and send it.",
    # Short words match less well, so the limit must know them too.
    "Hey Jarvis, stop.",
    "Switch back to laptop.",
    "Go back to sleep.",
    "Shut down Jarvis.",
]


class Verdict(Enum):
    MATCH = "match"
    UNSURE = "unsure"
    OTHER = "other"


class VoiceCheckError(Exception):
    """The check is set up but cannot run. The message can be spoken."""


# --------------------------------------------------
# SOUND TO NUMBERS
# --------------------------------------------------

def speech_only(audio):
    """16-bit samples without the quiet parts."""

    audio = np.asarray(audio, dtype=np.float32).reshape(-1)
    size = SAMPLE_RATE // 50
    count = len(audio) // size

    if count == 0:
        return audio[:0]

    frames = audio[:count * size].reshape(count, size)
    levels = np.sqrt(np.mean(frames ** 2, axis=1))
    loud = levels > max(60.0, 0.08 * np.percentile(levels, 95))

    # Keep the soft starts and ends of words.
    kept = np.convolve(loud, np.ones(7), mode="same") > 0

    return frames[kept].reshape(-1)


def _mel_filters(size=512, bins=80, low=20.0, high=8000.0):
    def mel(hertz):
        return 1127.0 * np.log(1.0 + hertz / 700.0)

    edges = np.linspace(mel(low), mel(high), bins + 2)
    points = mel(np.arange(size // 2 + 1) * SAMPLE_RATE / size)
    rise = (points - edges[:-2, None]) / (edges[1:-1] - edges[:-2])[:, None]
    fall = (edges[2:, None] - points) / (edges[2:] - edges[1:-1])[:, None]

    return np.maximum(0.0, np.minimum(rise, fall))


_FILTERS = _mel_filters()
_WINDOW = np.hamming(400)


def features(audio):
    """Kaldi-style log mel features, as the model was trained on."""

    frames = np.lib.stride_tricks.sliding_window_view(
        audio.astype(np.float64), 400
    )[::160]
    frames = frames - frames.mean(axis=1, keepdims=True)
    before = np.concatenate([frames[:, :1], frames[:, :-1]], axis=1)
    frames = (frames - 0.97 * before) * _WINDOW
    power = np.abs(np.fft.rfft(frames, 512)) ** 2
    mels = np.log(np.maximum(power @ _FILTERS.T, np.finfo(np.float32).eps))

    return (mels - mels.mean(axis=0)).astype(np.float32)


class SpeakerModel:
    def __init__(self, path=MODEL_FILE):
        import onnxruntime

        options = onnxruntime.SessionOptions()
        options.intra_op_num_threads = 2
        self._session = onnxruntime.InferenceSession(
            str(path), options, providers=["CPUExecutionProvider"]
        )

    def __call__(self, speech):
        """The voice in [speech], as a vector of length 1."""

        found = self._session.run(None, {"feats": features(speech)[None]})
        vector = found[0][0]

        return vector / np.linalg.norm(vector)


# --------------------------------------------------
# THE CHECK
# --------------------------------------------------

def _mean(vectors):
    vector = np.mean(vectors, axis=0)
    return vector / np.linalg.norm(vector)


def make_voiceprint(vectors):
    """What to save from several recordings of the user."""

    vectors = np.asarray(vectors)
    # How well each recording is recognised from the others.
    scores = [
        float(vector @ _mean(np.delete(vectors, index, axis=0)))
        for index, vector in enumerate(vectors)
    ]
    limit = float(np.clip(
        np.mean(scores) - 2.5 * np.std(scores) - 0.05,
        LOWEST_LIMIT, HIGHEST_LIMIT,
    ))

    return {
        "version": 1, "vector": _mean(vectors).tolist(), "limit": limit,
    }


class SpeakerCheck:
    def __init__(self, voiceprint, model):
        self._vector = np.asarray(voiceprint["vector"])
        self.limit = float(voiceprint["limit"])
        self._model = model

    def score(self, audio):
        """(similarity, seconds of speech)"""

        speech = speech_only(audio)
        seconds = len(speech) / SAMPLE_RATE

        if seconds < SHORTEST_COMMAND:
            return 0.0, seconds

        return float(self._model(speech) @ self._vector), seconds

    def judge(self, result, *, strict=False):
        """[strict] is for a yes to something risky."""

        score, seconds = result

        if seconds < SHORTEST_COMMAND:
            # A cough or a door gets no answer.
            return Verdict.UNSURE if strict else Verdict.OTHER

        if strict and seconds < SHORTEST_YES:
            return Verdict.UNSURE

        limit = self.limit + (STRICTER_BY if strict else 0)

        if score >= limit:
            return Verdict.MATCH

        # A yes comes from someone who already passed once, so ask again.
        if strict or score >= limit - UNSURE_WITHIN:
            return Verdict.UNSURE

        return Verdict.OTHER


def load_check():
    """The check, or None when no voice was learned yet.

    Raises when a voice was learned but cannot be checked: going on without
    the check would silently let everyone in.
    """

    if not VOICEPRINT_FILE.exists():
        return None

    try:
        voiceprint = json.loads(_unprotect(VOICEPRINT_FILE.read_bytes()))
        return SpeakerCheck(voiceprint, SpeakerModel())
    except Exception as error:
        raise VoiceCheckError(
            "I cannot check your voice, so I will not take commands. "
            "Please teach me your voice again."
        ) from error


# --------------------------------------------------
# STORAGE
# --------------------------------------------------

class _Blob(ctypes.Structure):
    _fields_ = [
        ("size", wintypes.DWORD), ("data", ctypes.POINTER(ctypes.c_char)),
    ]


def _crypt(function, data):
    buffer = ctypes.create_string_buffer(data, len(data))
    source = _Blob(len(data), ctypes.cast(buffer, ctypes.POINTER(ctypes.c_char)))
    result = _Blob()

    if not function(
        ctypes.byref(source), None, None, None, None, 1, ctypes.byref(result)
    ):
        raise OSError("Windows could not encrypt or decrypt the file.")

    try:
        return ctypes.string_at(result.data, result.size)
    finally:
        free = ctypes.windll.kernel32.LocalFree
        free.argtypes = [ctypes.c_void_p]
        free(ctypes.cast(result.data, ctypes.c_void_p))


def _protect(data):
    return _crypt(ctypes.windll.crypt32.CryptProtectData, data)


def _unprotect(data):
    return _crypt(ctypes.windll.crypt32.CryptUnprotectData, data)


def save_voiceprint(voiceprint):
    VOICEPRINT_FILE.parent.mkdir(exist_ok=True)
    # Replaced in one step, so a crash cannot leave half a file.
    new = VOICEPRINT_FILE.with_suffix(".new")
    new.write_bytes(_protect(json.dumps(voiceprint).encode()))
    new.replace(VOICEPRINT_FILE)


# --------------------------------------------------
# COMMANDS
# --------------------------------------------------

def download():
    if MODEL_FILE.exists():
        print("The model is already there.")
        return

    print("Downloading the voice model (26.5 MB)...")
    with urllib.request.urlopen(MODEL_URL, timeout=60) as response:
        data = response.read()

    if hashlib.sha256(data).hexdigest() != MODEL_SHA256:
        raise SystemExit("The download is damaged, so it was not saved.")

    MODEL_FILE.parent.mkdir(exist_ok=True)
    MODEL_FILE.write_bytes(data)
    print("Done.")


def learn():
    from voice.assistant import record

    if not MODEL_FILE.exists():
        download()

    model = SpeakerModel()
    vectors = []

    print(f"\nI will learn your voice from {len(SENTENCES)} sentences.")
    print("Sit where you normally do, and speak as you normally do.")
    print("Nobody else should talk. No sound is saved.")

    for number, sentence in enumerate(SENTENCES, 1):
        while True:
            input(f"\n{number}/{len(SENTENCES)}  Press Enter, then read:"
                  f"\n\n    {sentence}\n")
            audio = record()
            speech = speech_only(audio) if audio is not None else np.zeros(0)

            if len(speech) < SHORTEST_LESSON * SAMPLE_RATE:
                print("I did not hear enough. Let us try that one again.")
                continue

            vector = model(speech)

            if vectors and float(vector @ _mean(vectors)) < 0.3:
                print("That sounded different from the others. Try it again.")
                continue

            vectors.append(vector)
            break

    voiceprint = make_voiceprint(vectors)
    save_voiceprint(voiceprint)
    print("\nI know your voice now, and will only listen to you.")
    print("Try it, also with someone else: python -m voice.speaker_check test")


def test():
    from voice.assistant import record

    check = load_check()

    if check is None:
        raise SystemExit("Teach me your voice first: use learn.")

    print(f"A command needs {check.limit:.2f}, a yes "
          f"{check.limit + STRICTER_BY:.2f}. Press Ctrl+C to stop.")

    try:
        while True:
            audio = record()
            if audio is None:
                continue
            result = check.score(audio)
            print(f"\n>>> {result[0]:.2f}  command: "
                  f"{check.judge(result).value}, yes: "
                  f"{check.judge(result, strict=True).value}\n")
    except KeyboardInterrupt:
        pass


def forget():
    VOICEPRINT_FILE.unlink(missing_ok=True)
    print("Your voice is forgotten. JARVIS now listens to anyone.")


if __name__ == "__main__":
    commands = {
        "learn": learn, "test": test, "forget": forget, "download": download,
    }

    if len(sys.argv) != 2 or sys.argv[1] not in commands:
        raise SystemExit(__doc__)

    try:
        commands[sys.argv[1]]()
    except VoiceCheckError as error:
        raise SystemExit(str(error))
