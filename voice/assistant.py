
import speech_recognition as sr
import ctypes
import re
import requests
import sounddevice as sd
import subprocess
import sys
import threading
import time
import numpy as np

from pathlib import Path
from collections import deque
from uuid import uuid4
from openwakeword.model import Model

# Import local computer-control functions
try:
    from . import learning, phone_link, speaking, system_control
    from .speaker_check import Verdict, VoiceCheckError, load_check
except ImportError:
    import learning
    import phone_link
    import speaking
    import system_control
    from speaker_check import Verdict, VoiceCheckError, load_check

handle_local_command = system_control.handle_local_command


# --------------------------------------------------
# CONFIGURATION
# --------------------------------------------------

SAMPLE_RATE = 16000
FRAME_SIZE = 1280
WAKE_THRESHOLD = 0.5

# Indian English knows Indian names and companies better. The phone uses it too.
LANGUAGE = "en-IN"

BACKEND_URL = "http://127.0.0.1:8000/chat"

recognizer = sr.Recognizer()

# The conversation with the chat backend, which keeps what was said. Its number
# is saved, so that it goes on after a restart.
CURRENT_SESSION_ID = str(uuid4())
SESSION_FILE = Path(__file__).with_name("private") / "conversation.txt"

# Recognises the user's voice. None until they taught it with
# "python -m voice.speaker_check learn".
VOICE_CHECK = None

# The user's phone. None until it was linked with
# "python -m voice.phone_link pair".
PHONE = None

# Whether the user is talking to the phone. What they say then goes there until
# they name the laptop, ask for something only it can do, or say "sleep".
TALKING_TO_PHONE = False

# Whether the user has just cut in while JARVIS spoke or worked.
CUT_IN = False

# What JARVIS said last, for "say that again" and, after a cut, "go on".
LAST_SAID = ""

# The last command if it got no answer, for "try again": the device, the words
# and whether it went on from the one before.
UNANSWERED = None

# What the user said to leave a question of the phone, such as "go to sleep".
SAID_INSTEAD = None

# How loud the room was when nobody spoke.
ROOM_NOISE = None


# --------------------------------------------------
# TEXT TO SPEECH
# --------------------------------------------------

def as_spoken(text):
    """The text without signs that a voice skips or reads out wrongly."""

    text = re.sub(r"[*#_`]", "", str(text))

    # "₹1,106.00" is said "1,106 rupees".
    text = re.sub(
        r"(?:₹|\bRs\.?)\s*(\d[\d,]*(?:\.\d+)?)",
        lambda found: re.sub(r"\.0+$", "", found[1]) + " rupees",
        text
    )

    return re.sub(r"\s+", " ", text).strip()


def speak(text, may_interrupt=True):
    """Says the text. Returns whether the user cut in."""

    global CUT_IN, LAST_SAID

    if not text:
        return False

    print(f"\nJARVIS: {text}")

    LAST_SAID = text
    clean_text = as_spoken(text)

    if not clean_text:
        return False

    if may_interrupt:

        try:

            # Its own "Hey JARVIS" must not interrupt it.
            name_score = (
                None if "jarvis" in clean_text.lower() else new_name_score()
            )

            if speaking.play(speaking.sound_of(clean_text), name_score):

                print("You cut in.")

                CUT_IN = True

                return True

            return False

        except Exception as error:

            print(f"Speaking without listening: {type(error).__name__}")

    speak_alone(clean_text)

    return False


def speak_whole(text):
    """For questions that need a yes: nobody may cut them short."""

    return speak(text, may_interrupt=False)


def speak_alone(clean_text):
    """Speaks in another process, without listening."""

    try:

        speech_script = Path(__file__).with_name(
            "speak_text.py"
        )

        subprocess.run(
            [sys.executable, str(speech_script)],
            input=clean_text,
            encoding="utf-8",
            check=True
        )

    except subprocess.CalledProcessError as error:

        print(f"TTS process error: {error}")

    except Exception as error:

        print(f"TTS error: {error}")


# --------------------------------------------------
# OFFLINE WAKE-WORD DETECTION
# --------------------------------------------------

WAKE_WORD = None


def new_name_score():
    """A function that tells how much a frame completes "Hey JARVIS"."""

    global WAKE_WORD

    if WAKE_WORD is None:

        print("\nLoading offline wake-word model...")

        WAKE_WORD = Model(
            wakeword_models=["hey_jarvis"],
            inference_framework="onnx"
        )

    # Forget the sound from before.
    WAKE_WORD.reset()

    return lambda frame: float(
        np.max(WAKE_WORD.predict(frame)["hey_jarvis"])
    )


def listen_for_wake_word():

    try:

        name_score = new_name_score()

        print(
            "JARVIS is listening for 'Hey JARVIS'..."
        )

        with sd.InputStream(
            samplerate=SAMPLE_RATE,
            channels=1,
            dtype="int16",
            blocksize=FRAME_SIZE
        ) as stream:

            while True:

                audio, overflowed = stream.read(FRAME_SIZE)

                if overflowed:
                    continue

                audio_frame = np.squeeze(audio)

                if name_score(audio_frame) >= WAKE_THRESHOLD:

                    print("\nWake word detected!")

                    return True

    except KeyboardInterrupt:
        raise

    except Exception as error:

        print(f"Wake-word detection error: {error}")

        return False


# --------------------------------------------------
# AUTOMATIC SPEECH DETECTION
# --------------------------------------------------

class EarlyHearing:
    """Works out what was said while record() still waits for the silence.

    A pause of a third of a second may be the end. If the user goes on, the
    result is thrown away, and the next pause starts a new one.
    """

    # So that somebody who often pauses does not cause endless requests.
    MOST = 4

    def __init__(self, understand):
        self._understand = understand
        self._work = None
        self._count = 0

    def pause(self, audio):

        if self._count >= self.MOST:
            return

        self._count += 1

        # Bound here, because a later pause replaces it.
        work = self._work = {"done": threading.Event()}

        def run():

            try:
                work["result"] = self._understand(audio)
            except Exception as error:
                work["error"] = error
            finally:
                work["done"].set()

        threading.Thread(target=run, daemon=True).start()

    def goes_on(self):

        self._work = None

    def is_ready(self):
        """Whether waiting any longer has no use."""

        work = self._work

        if work is None or not work["done"].is_set():
            return False

        command = work["result"][2] if "result" in work else None

        # "Remind me to" is hardly the whole command.
        return not (command and UNFINISHED.search(command))

    def result(self, audio):
        """What was understood. Works it out now if nothing is on its way."""

        work = self._work

        if work is None:
            return self._understand(audio)

        work["done"].wait()

        if "error" in work:
            raise work["error"]

        return work["result"]


UNFINISHED = re.compile(
    r"\b(?:and|or|but|to|the|a|an|on|in|at|of|for|with|that|saying|my|from"
    r"|is|by|about)$",
    re.IGNORECASE
)


def record(is_over=lambda: False, early=None):
    """Record until silence. None when nobody spoke.

    Raises Interrupted as soon as is_over() is true. With [early], an
    EarlyHearing, it ends sooner once the words are known.
    """

    global ROOM_NOISE

    FRAME_DURATION = 0.1

    FRAME_SAMPLES = int(
        SAMPLE_RATE * FRAME_DURATION
    )

    SILENCE_DURATION = 1.2
    SHORTEST_SILENCE = 0.8
    PAUSE = 0.3
    MAX_RECORDING_DURATION = 20
    SPEECH_START_TIMEOUT = 8

    SILENCE_FRAMES = int(
        SILENCE_DURATION / FRAME_DURATION
    )

    MAX_FRAMES = int(
        MAX_RECORDING_DURATION / FRAME_DURATION
    )

    START_TIMEOUT_FRAMES = int(
        SPEECH_START_TIMEOUT / FRAME_DURATION
    )

    with sd.InputStream(
        samplerate=SAMPLE_RATE,
        channels=1,
        dtype="int16",
        blocksize=FRAME_SAMPLES
    ) as stream:

        # Calibrate background noise.
        noise_levels = []
        first_frames = []

        # Not after a cut: the user is already talking.
        is_noise_known = CUT_IN and ROOM_NOISE is not None

        ambient_noise = ROOM_NOISE if is_noise_known else 0

        for _ in range(0 if is_noise_known else 5):

            audio, overflowed = stream.read(
                FRAME_SAMPLES
            )

            if overflowed:
                continue

            level = np.sqrt(
                np.mean(
                    audio.astype(np.float32) ** 2
                )
            )

            noise_levels.append(level)
            first_frames.append(audio.copy())

        if noise_levels:

            quietest = sorted(noise_levels)

            # A jump means that the user is already talking, which is not noise.
            ambient_noise = float(
                np.mean(noise_levels)
                if quietest[-1] < 3 * quietest[0]
                else quietest[min(1, len(quietest) - 1)]
            )

        # Measured again next time, in case the room gets louder.
        ROOM_NOISE = None if is_noise_known else ambient_noise

        threshold = max(
            350,
            ambient_noise * 2.5
        )

        # The words they have already said belong to the command.
        is_talking = noise_levels and noise_levels[-1] > threshold
        heard_already = deque(first_frames if is_talking else ())

        print("Waiting for speech...")

        audio_frames = []
        pre_roll = deque(maxlen=3)

        speech_started = False
        silence_counter = 0
        wait_counter = 0

        # Record until silence or maximum duration.
        while len(audio_frames) < MAX_FRAMES:

            if is_over():
                raise speaking.Interrupted

            if heard_already:

                audio, overflowed = heard_already.popleft(), False

            else:

                audio, overflowed = stream.read(
                    FRAME_SAMPLES
                )

            if overflowed:
                continue

            audio = audio.copy()

            volume = np.sqrt(
                np.mean(
                    audio.astype(np.float32) ** 2
                )
            )

            if not speech_started:

                pre_roll.append(audio)

                wait_counter += 1

                if volume > threshold:

                    speech_started = True

                    print(
                        "Speech detected. Recording..."
                    )

                    audio_frames.extend(pre_roll)

                elif wait_counter >= START_TIMEOUT_FRAMES:

                    print(
                        "No speech detected. Continuing..."
                    )

                    return None

            else:

                audio_frames.append(audio)

                if volume < threshold:

                    silence_counter += 1

                    if early and silence_counter == round(
                        PAUSE / FRAME_DURATION
                    ):
                        early.pause(np.concatenate(audio_frames, axis=0))

                else:

                    silence_counter = 0

                    if early:
                        early.goes_on()

                if silence_counter >= SILENCE_FRAMES or (
                    early
                    and silence_counter >= round(
                        SHORTEST_SILENCE / FRAME_DURATION
                    )
                    and early.is_ready()
                ):

                    print("Speech completed.")

                    break

        if not audio_frames:
            return None

        return np.concatenate(
            audio_frames,
            axis=0
        )


# --------------------------------------------------
# WHOSE VOICE
# --------------------------------------------------

def is_users_voice(result, strict=False):
    """Whether the user spoke. Asks for a repeat when it is unsure."""

    global LAST_SAID

    if VOICE_CHECK is None:
        return True

    verdict = VOICE_CHECK.judge(result, strict=strict)

    if verdict is Verdict.MATCH:
        return True

    print(f"Voice check: {verdict.value} ({result[0]:.2f})")

    if verdict is Verdict.UNSURE:

        said = LAST_SAID

        speak(
            "I need to be sure it is you. Please say: yes, confirm."
            if strict
            else "Please say that again."
        )

        LAST_SAID = said

    # Anyone else is ignored without a word.
    return False


def is_yes_to_pending(command):

    return (
        system_control.PENDING_ACTION is not None
        and system_control.is_yes(command)
    )


def name_was_said(audio):
    """Whether "Hey JARVIS" is in the recording. Anyone may say it."""

    name_score = new_name_score()

    # The model needs some sound before the name.
    audio = np.concatenate([
        np.zeros(SAMPLE_RATE, dtype=np.int16),
        np.asarray(audio, dtype=np.int16).reshape(-1),
        np.zeros(FRAME_SIZE * 3, dtype=np.int16)
    ])

    return any(
        name_score(audio[start:start + FRAME_SIZE]) >= WAKE_THRESHOLD
        for start in range(0, len(audio) - FRAME_SIZE + 1, FRAME_SIZE)
    )


def understand(audio):
    """How the voice scored, whose it is, and the words if it is the user's.

    The voice is checked before recognition, so that the speech of other
    people is not sent to Google.
    """

    result = VOICE_CHECK and VOICE_CHECK.score(audio)
    verdict = VOICE_CHECK.judge(result) if VOICE_CHECK else Verdict.MATCH

    if verdict is not Verdict.MATCH:
        return result, verdict, None

    try:

        command = recognizer.recognize_google(
            sr.AudioData(audio.tobytes(), SAMPLE_RATE, 2),
            language=LANGUAGE
        )

    except sr.UnknownValueError:

        command = ""

    return result, verdict, command.strip()


def hear(phone_scrolls=False):
    """Listens once. Returns the user's words and how their voice scored.

    While the phone scrolls, its videos may drown out a "stop". So its name is
    enough to stop it, and so is a voice that is only perhaps the user's:
    stopping does no harm. "Hey JARVIS" is always heard, because the laptop
    finds it without Google.
    """

    print("\nListening for your command...")

    watch = speaking.NameWatch(new_name_score) if phone_scrolls else None

    try:

        early = EarlyHearing(understand)

        recorded_audio = (
            record(watch.heard, early=early) if watch
            else record(early=early)
        )

        if recorded_audio is None:
            return None

        result, verdict, command = early.result(recorded_audio)

        if phone_scrolls and verdict is Verdict.UNSURE:

            print("Perhaps your voice, so the scrolling stops.")

            return STOP_SCROLLING, result

        if verdict is not Verdict.MATCH and name_was_said(recorded_audio):

            print("You: Hey JARVIS")

            return ITS_NAME, result

        if not is_users_voice(result):
            return None

        if not command:

            print("Sorry, I could not understand.")

            return None

        print(f"You: {command}")

        return command, result

    except speaking.Interrupted:

        return STOP_SCROLLING, None

    except sr.RequestError as error:

        print(
            f"Speech recognition service error: {error}"
        )

        return None

    except KeyboardInterrupt:
        raise

    except Exception as error:

        print(f"Listening error: {error}")

        return None

    finally:

        if watch:
            watch.close()


def phone_scrolls():

    return PHONE is not None and PHONE.is_scrolling


def listen():

    heard = hear(phone_scrolls())

    if heard is None:
        return None

    command, result = heard

    if is_yes_to_pending(command) and not is_users_voice(
        result, strict=True
    ):
        return None

    return command


# --------------------------------------------------
# THE USER'S PHONE
# --------------------------------------------------

def hear_for_phone():
    """The user's words, and whether it was surely their voice."""

    global CUT_IN, SAID_INSTEAD

    heard = hear()

    if heard is None:
        return None

    # They answered a question that they did not hear to its end.
    CUT_IN = False

    command, result = heard

    if leaves_phone(command):

        # That is no answer, so the phone gives the command up.
        SAID_INSTEAD = command

        raise speaking.Interrupted

    return command, (
        VOICE_CHECK.judge(result, strict=True) is Verdict.MATCH
    )


def stop_scrolling():

    global TALKING_TO_PHONE, CUT_IN

    TALKING_TO_PHONE = True

    run_on_phone(STOP_SCROLLING, follow_up=True)

    # Another "stop" right after it must not close JARVIS.
    CUT_IN = True


def run_on_phone(command, follow_up=False):

    global UNANSWERED

    if PHONE is None:

        speak(
            "Your phone is not linked yet. "
            "Run phone link pair on this laptop first."
        )

    elif VOICE_CHECK is None:

        # The user wants only their own voice to reach the phone.
        speak(
            "I must know your voice before I send anything to your phone. "
            "Run speaker check learn first."
        )

    else:

        # "Hey JARVIS" stops a command that takes too long.
        watch = speaking.NameWatch(new_name_score)

        def after_watch(action):

            def run(*args):

                watch.close()

                return action(*args)

            return run

        UNANSWERED = ("phone", command, follow_up)

        try:

            if PHONE.run(
                command,
                after_watch(speak),
                after_watch(hear_for_phone),
                follow_up=follow_up,
                ask=after_watch(speak_whole),
                is_interrupted=watch.heard
            ):
                UNANSWERED = None

        finally:

            watch.close()


# --------------------------------------------------
# SEND MESSAGE TO NVIDIA BACKEND
# --------------------------------------------------

def load_session():
    """Goes on with the conversation from before the restart."""

    global CURRENT_SESSION_ID

    try:

        saved = SESSION_FILE.read_text(encoding="utf-8").strip()

        if re.fullmatch(r"[\w-]{8,128}", saved):

            CURRENT_SESSION_ID = saved

            return

    except OSError:
        pass

    start_session(str(uuid4()))


def start_session(session_id):

    global CURRENT_SESSION_ID

    CURRENT_SESSION_ID = session_id

    try:

        SESSION_FILE.parent.mkdir(exist_ok=True)

        SESSION_FILE.write_text(session_id, encoding="utf-8")

    except OSError as error:

        print(f"Could not save the conversation: {error}")


def wait_for(work):
    """Runs work() while listening for "Hey JARVIS", which gives it up."""

    results = []

    thread = threading.Thread(
        target=lambda: results.append(work()),
        daemon=True
    )
    thread.start()

    watch = speaking.NameWatch(new_name_score)

    try:

        while thread.is_alive():

            if watch.heard():
                raise speaking.Interrupted

            thread.join(0.1)

    finally:

        watch.close()

    return results[0]


def ask_jarvis(message):

    """Returns the reply, and whether it really is an answer."""

    print("\nSending message to NVIDIA...")

    try:

        response = requests.post(
            BACKEND_URL,
            json={
                "message": message,
                "session_id": CURRENT_SESSION_ID,
                "spoken": True
            },
            timeout=60
        )

        response.raise_for_status()

        data = response.json()

        print("Received response from backend.")

        print(
            f"Conversation session: {CURRENT_SESSION_ID}"
        )

        return data.get(
            "jarvis_response",
            "I received an empty response from my AI backend."
        ), True

    except requests.exceptions.HTTPError as error:

        print(f"Backend HTTP error: {error}")

        try:
            print("Backend details:", response.text)
        except Exception:
            pass

        return (
            "I encountered an error while processing "
            "your request."
        ), False

    except requests.exceptions.Timeout:

        print("Backend request timed out.")

        return (
            "My AI backend is taking too long to respond. "
            "Please try again."
        ), False

    except requests.exceptions.ConnectionError:

        print("Could not connect to backend.")

        return (
            "I cannot connect to my AI backend. "
            "Please make sure the server is running."
        ), False

    except requests.exceptions.RequestException as error:

        print(f"Backend connection error: {error}")

        return "I encountered a backend connection problem.", False

    except Exception as error:

        print(f"Unexpected error: {error}")

        return "Something went wrong while processing your request.", False


# --------------------------------------------------
# COMMAND HELPERS
# --------------------------------------------------

def normalize_command(command):

    command = command.lower().strip()

    command = re.sub(
        r"[.!?,]+$",
        "",
        command
    )

    return command


def is_sleep_command(command):

    command = as_heard(command)

    # A plain "pause" is for the music.
    if command in {"pause jarvis", "jarvis pause"}:
        return True

    # "I want you to sleep now" means the same as "sleep".
    command = re.sub(
        r"^(?:(?:hey |ok )?jarvis[\s,]+|please |you can |you may "
        r"|(?:can|could|will) you |i want you to |now |ok(?:ay)? |just )+",
        "",
        command
    )
    command = re.sub(
        rf"(?:[\s,]+(?:jarvis|please|now|for now|{_ON_LAPTOP}))+$",
        "",
        command
    )

    sleep_commands = {

        "sleep",
        "go to sleep",
        "go back to sleep",
        "sleep mode",
        "stop listening",
        "stop listening to me",
        "stop listening jarvis",
        "standby",
        "enter standby",
        "back to standby",
        "go to standby",
        "go back to standby",
        "standby mode",
        "go into standby"

    }

    return command in sleep_commands


# --------------------------------------------------
# BACK TO THE LAPTOP, AND CLOSING JARVIS
# --------------------------------------------------

ITS_NAME = "hey jarvis"

_ON_LAPTOP = r"(?:on|in|from) (?:(?:the|my|this) )?(?:laptop|computer|pc)"

_BEFORE = (
    r"(?:(?:hey|ok|okay|please|now|no|just|jarvis|(?:can|could|will) you"
    r"|you can|i (?:want|need|said|told|asked) you(?: to)?|i said|go ahead and)"
    r"[\s,]+)*"
)
_AFTER = r"(?:[\s,]+(?:jarvis|please|now|again|only|instead|mode))*"

# "Search to laptop" is what "switch to laptop" is often heard as. "Switch on
# my laptop" means something else.
BACK_TO_LAPTOP = re.compile(
    rf"{_BEFORE}(?:"
    r"(?:(?:switch|search|which|go|come|get|shift|move|change|return)"
    r"(?: back| over| yourself| it)* to|(?:(?:switch|go|come|get) )?back(?: to| on| in)?"
    r"|talk to|listen on|use|work on)"
    rf" (?:(?:the|my|this) )?(?:laptop|computer|pc){_AFTER}"
    r"|(?:leave|exit|disconnect(?: from)?|stop (?:using|controlling|talking to)"
    rf"|get (?:out of|off)) (?:the |my )?(?:phone|mobile){_AFTER}"
    r")(?:(?:[\s,]+(?:and|then))+\s+(?P<more>.+))?"
)

# Never "shut down my laptop": that is not JARVIS.
CLOSES = re.compile(
    rf"{_BEFORE}(?:"
    r"(?:shut ?down|exit|quit|close|stop|turn off|switch off|terminate)"
    r" (?:jarvis|yourself)"
    r"|(?:turn|switch|shut) (?:jarvis|yourself) (?:off|down)"
    r"|shut ?down|exit|quit"
    rf")(?:[\s,]+(?:jarvis|yourself|completely|please|now|{_ON_LAPTOP}))*"
)

ONLY_NAME = re.compile(
    r"(?:(?:hey|hi|hello|ok|okay)[\s,]+)?jarvis(?:[\s,]+(?:jarvis|are you there))*"
)

THANKS = re.compile(
    r"(?:(?:ok|okay|great|good)[\s,]+)*(?:thank you|thanks)"
    r"(?:[\s,]+(?:so much|very much|a lot|jarvis))*"
)

# What process_command() returns when JARVIS should wait for its name again.
STANDBY = "standby"


def as_heard(command):
    """In small letters, and "s l e e p" as the word it spells."""

    return re.sub(
        r"\b(?:[a-z] ){2,}[a-z]\b",
        lambda spelled: spelled[0].replace(" ", ""),
        normalize_command(command)
    )


def leaves_phone(command):
    """Whether this can never be an answer to a question of the phone."""

    words = as_heard(command)

    return bool(
        is_sleep_command(command) or CLOSES.fullmatch(words)
        or BACK_TO_LAPTOP.fullmatch(words) or ONLY_NAME.fullmatch(words)
    )


# --------------------------------------------------
# WHAT WAS SAID BEFORE
# --------------------------------------------------

# After a cut these only mean that JARVIS should be quiet.
HUSH = re.compile(
    r"(?:(?:ok|okay|no|please|jarvis)[\s,]+)*(?:stop(?: it| talking)?|wait"
    r"(?: a (?:minute|second|moment))?|hold on|(?:be )?quiet|enough|cancel"
    r"(?: it| that)?|shut up|never ?mind|that(?:'s| is) enough)"
    r"(?:[\s,]+(?:it|please|jarvis|now))*"
)

# What is sent to the phone, and what the user says for it.
STOP_SCROLLING = "stop scrolling"

ENDS_SCROLLING = re.compile(
    r"(?:(?:hey|ok|okay|please|now|jarvis)[\s,]+)*(?:stop|pause|end)"
    r"(?: the| that| it)?(?: scrolling)?(?: (?:it|now|please|jarvis|(?:the )?"
    r"(?:reels?|shorts?)))*"
)

GO_ON = re.compile(
    r"(?:(?:ok|okay|no|please)[\s,]+)*(?:go on|go ahead|continue|carry on"
    r"|keep going|finish)(?: please| talking| reading)?"
)

REPEAT = re.compile(
    r"(?:(?:please|sorry|can you|could you)[\s,]+)*(?:repeat(?: that| it)?"
    r"|say (?:that|it) again|what did you (?:just )?say|come again)"
    r"(?: again| please)?"
)

_LAST_COMMAND = (
    r"(?: with)?(?: the| my)? (?:last|previous|same) (?:command|one|thing|task)"
    r"(?: (?:that )?i (?:gave|told|asked)(?: to)? you(?: to do)?)?(?: again)?"
)

TRY_AGAIN = re.compile(
    # "It is online, check it again."
    r"(?:.{0,30}\b(?:online|on|connected|back|working|running)(?: now)?"
    r"[\s,]+(?:and |so )?)?(?:(?:please|now|just|ok|okay)[\s,]+)*(?:"
    r"(?:try|check|do|run|send)(?: it| that| this)?(?: once)? (?:again|once more)"
    r"|retry(?: it| that)?"
    r"|(?:proceed|continue|go on|go ahead|carry on)(?: with (?:it|that|this))?"
    rf"|(?:proceed|continue|go on|go ahead|repeat|retry|do|run|try){_LAST_COMMAND}"
    r")(?: please| now)?"
)

NEW_CONVERSATION = {

    "new conversation",
    "start a new conversation",
    "forget this conversation",
    "forget our conversation"

}


# --------------------------------------------------
# PROCESS USER COMMAND
# --------------------------------------------------

def process_command(command):

    global TALKING_TO_PHONE, CUT_IN, UNANSWERED

    if not command:
        return True

    command = command.strip()

    if not command:
        return True

    words = as_heard(command)
    has_cut_in, CUT_IN = CUT_IN, False
    unanswered, UNANSWERED = UNANSWERED, None

    if phone_scrolls() and (
        ENDS_SCROLLING.fullmatch(words) or HUSH.fullmatch(words)
    ):

        stop_scrolling()

        return True

    if has_cut_in and HUSH.fullmatch(words):

        # Otherwise "stop" would close JARVIS.
        print("Okay.")

        return True

    if REPEAT.fullmatch(words) or (
        has_cut_in and not unanswered and GO_ON.fullmatch(words)
    ):

        speak(LAST_SAID)

        return True

    back = BACK_TO_LAPTOP.fullmatch(words)

    if back:

        TALKING_TO_PHONE = False

        if back["more"]:
            return process_command(back["more"])

        speak("Okay, I am back on the laptop.")

        return True

    if ONLY_NAME.fullmatch(words):

        # As after the wake word: a new start, on the laptop.
        TALKING_TO_PHONE = False

        speak("Yes? I am on the laptop.")

        return True

    if THANKS.fullmatch(words):

        speak("You're welcome.")

        return True

    if is_sleep_command(command):

        TALKING_TO_PHONE = False

        return STANDBY

    if words in NEW_CONVERSATION and not TALKING_TO_PHONE:

        start_session(str(uuid4()))

        speak("Okay, we start again.")

        return True

    shutdown_commands = {

        "stop",
        "exit",
        "quit",
        "shutdown",
        "jarvis stop",
        "jarvis shutdown"

    }

    if words in shutdown_commands or CLOSES.fullmatch(words):

        speak_whole("Shutting down. Goodbye!")

        return False

    # A device that the user names always wins.
    place, command = phone_link.route(command)
    was_talking = TALKING_TO_PHONE

    if unanswered and TRY_AGAIN.fullmatch(words):

        place, command, was_talking = unanswered

        print(f"Trying again: {command}")

    elif place is None:

        if system_control.is_only_for_here(command):
            place = "laptop"
        elif was_talking or (PHONE and phone_link.only_phone(command)):
            place = "phone"

    TALKING_TO_PHONE = place == "phone"
    started = time.monotonic()

    if place == "phone":

        run_on_phone(command, follow_up=was_talking)

        learning.record("phone", command, UNANSWERED is None, started)

        return True

    # Check local computer-control commands first.
    # While a file question is open, only the user's exact words answer it.
    meant = system_control.PENDING_ACTION is None and learning.meant(command)

    local_response = handle_local_command(meant or command)

    if local_response:

        learning.record(
            "laptop", command, learning.worked(local_response), started
        )

        # A question that needs a yes is heard to its end.
        speak(
            local_response,
            may_interrupt=system_control.PENDING_ACTION is None
        )

        return True

    # Send other commands to NVIDIA.
    UNANSWERED = ("laptop", command, False)

    response, is_answered = wait_for(lambda: ask_jarvis(command))

    learning.record("chat", command, is_answered, started)

    if is_answered:
        UNANSWERED = None

    speak(response)

    return True


# --------------------------------------------------
# CONTINUOUS CONVERSATION MODE
# --------------------------------------------------

def continuous_conversation():

    global CUT_IN, SAID_INSTEAD

    if phone_scrolls():
        stop_scrolling()

    speak(
        "Yes, I'm listening. "
        "You can give me your commands."
    )

    print("\n" + "=" * 50)

    print(
        "CONTINUOUS CONVERSATION MODE ACTIVE"
    )

    print(
        "Say 'sleep' to return to wake-word mode."
    )

    print(
        "Say 'exit' or 'shutdown' to close JARVIS."
    )

    print(
        "Say 'switch to laptop' or 'Hey JARVIS' to leave your phone."
    )

    print("=" * 50)

    while True:

        try:

            command = SAID_INSTEAD or listen()
            SAID_INSTEAD = None

            if not command:
                continue

            should_continue = process_command(
                command
            )

            # Return to standby without resetting
            # the current conversation session.
            if should_continue == STANDBY:

                speak(
                    "Going back to standby mode. "
                    "Say Hey JARVIS when you need me."
                )

                print(
                    "\nJARVIS is back in standby mode."
                )

                return True

            if should_continue is False:

                return False

        except KeyboardInterrupt:
            raise

        except speaking.Interrupted:

            # It heard its name while it was working.
            if not CUT_IN and not SAID_INSTEAD:

                speak_whole("Yes?")

                CUT_IN = True

        except Exception as error:

            print(
                f"Conversation error: {error}"
            )

            speak(
                "Something went wrong. Please try again."
            )

            continue


# --------------------------------------------------
# MAIN ASSISTANT LOOP
# --------------------------------------------------

ONLY_COPY = None


def is_only_copy():
    """Whether no other JARVIS runs on this laptop.

    Two would both hear the user and send every command to the phone twice,
    where the second one cancels the first. Windows forgets the mark when the
    program ends, however it ends.
    """

    global ONLY_COPY

    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.CreateMutexW.restype = ctypes.c_void_p
    kernel32.CreateMutexW.argtypes = [
        ctypes.c_void_p, ctypes.c_int, ctypes.c_wchar_p
    ]

    mark = kernel32.CreateMutexW(None, False, "Local\\jarvis-voice-client")

    # 183: somebody else has made it.
    if ctypes.get_last_error() == 183:

        kernel32.CloseHandle(ctypes.c_void_p(mark))

        return False

    ONLY_COPY = mark

    return True


def main():

    global VOICE_CHECK, PHONE

    if not is_only_copy():

        print(
            "\nJARVIS is already running in another window. "
            "Close that one first (Ctrl+C there), then start it here."
        )

        speak_alone("JARVIS is already running in another window.")

        return

    try:

        PHONE = phone_link.load_link()

    except phone_link.PhoneLinkError as error:

        print(f"Phone link error: {error.__cause__}")

        speak(str(error))

    try:

        VOICE_CHECK = load_check()

    except VoiceCheckError as error:

        print(f"Voice check error: {error.__cause__}")

        speak(str(error))

        return

    if VOICE_CHECK is None:

        print(
            "\nAnyone can give commands. To allow only your voice, run: "
            "python -m voice.speaker_check learn"
        )

    load_session()

    speak(
        "JARVIS is online. "
        "Say Hey JARVIS to activate me."
    )

    while True:

        try:

            activated = listen_for_wake_word()

            if not activated:

                print(
                    "Wake-word detection stopped."
                )

                break

            should_continue = continuous_conversation()

            if should_continue is False:

                break

        except KeyboardInterrupt:

            print(
                "\nJARVIS interrupted by user."
            )

            speak_whole(
                "Shutting down. Goodbye!"
            )

            break

        except Exception as error:

            print(
                f"Unexpected assistant error: {error}"
            )

            speak(
                "I encountered an unexpected error. "
                "Please try again."
            )


# --------------------------------------------------
# START JARVIS
# --------------------------------------------------

if __name__ == "__main__":

    main()
