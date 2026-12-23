
import speech_recognition as sr
import re
import requests
import sounddevice as sd
import subprocess
import sys
import threading
import numpy as np

from pathlib import Path
from collections import deque
from uuid import uuid4
from openwakeword.model import Model

# Import local computer-control functions
try:
    from . import phone_link, speaking, system_control
    from .speaker_check import Verdict, VoiceCheckError, load_check
except ImportError:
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

def record(is_over=lambda: False):
    """Record until silence. None when nobody spoke.

    Raises Interrupted as soon as is_over() is true.
    """

    global ROOM_NOISE

    FRAME_DURATION = 0.1

    FRAME_SAMPLES = int(
        SAMPLE_RATE * FRAME_DURATION
    )

    SILENCE_DURATION = 1.2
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

        if noise_levels:
            ambient_noise = float(np.mean(noise_levels))

        # Measured again next time, in case the room gets louder.
        ROOM_NOISE = None if is_noise_known else ambient_noise

        threshold = max(
            350,
            ambient_noise * 2.5
        )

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

                else:

                    silence_counter = 0

                if silence_counter >= SILENCE_FRAMES:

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
            else "I am not sure that was you. Please say it again."
        )

        LAST_SAID = said

    # Anyone else is ignored without a word.
    return False


def is_yes_to_pending(command):

    return (
        system_control.PENDING_ACTION is not None
        and system_control.is_yes(command)
    )


def hear(phone_scrolls=False):
    """Listens once. Returns the user's words and how their voice scored.

    While the phone scrolls, its videos may drown out a "stop". So its name is
    enough to stop it, and so is a voice that is only perhaps the user's:
    stopping does no harm.
    """

    print("\nListening for your command...")

    watch = speaking.NameWatch(new_name_score) if phone_scrolls else None

    try:

        recorded_audio = record(watch.heard) if watch else record()

        if recorded_audio is None:
            return None

        # Before recognition, so that the speech of other people is
        # not sent to Google.
        result = VOICE_CHECK and VOICE_CHECK.score(recorded_audio)

        if (
            phone_scrolls and VOICE_CHECK
            and VOICE_CHECK.judge(result) is Verdict.UNSURE
        ):

            print("Perhaps your voice, so the scrolling stops.")

            return STOP_SCROLLING, result

        if not is_users_voice(result):
            return None

        audio_data = sr.AudioData(
            recorded_audio.tobytes(),
            SAMPLE_RATE,
            2
        )

        command = recognizer.recognize_google(
            audio_data,
            language=LANGUAGE
        )

        print(f"You: {command}")

        return command.strip(), result

    except speaking.Interrupted:

        return STOP_SCROLLING, None

    except sr.UnknownValueError:

        print("Sorry, I could not understand.")

        return None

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

    global CUT_IN

    heard = hear()

    if heard is None:
        return None

    # They answered a question that they did not hear to its end.
    CUT_IN = False

    command, result = heard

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
                "session_id": CURRENT_SESSION_ID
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

    command = normalize_command(command)

    # A plain "pause" is for the music.
    if command in {"pause jarvis", "jarvis pause"}:
        return True

    # "I want you to sleep now" means the same as "sleep".
    command = re.sub(
        r"^(?:(?:hey |ok )?jarvis[\s,]+|please |you can |you may "
        r"|(?:can|could|will) you |i want you to |now )+",
        "",
        command
    )
    command = re.sub(
        r"(?:[\s,]+(?:jarvis|please|now|for now))+$",
        "",
        command
    )

    sleep_commands = {

        "sleep",
        "go to sleep",
        "stop listening",
        "stop listening jarvis",
        "standby",
        "enter standby",
        "back to standby",
        "go into standby"

    }

    return command in sleep_commands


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

    words = normalize_command(command)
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

    if words in shutdown_commands:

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

    if place == "phone":

        run_on_phone(command, follow_up=was_talking)

        return True

    # Check local computer-control commands first.
    local_response = handle_local_command(command)

    if local_response:

        # A question that needs a yes is heard to its end.
        speak(
            local_response,
            may_interrupt=system_control.PENDING_ACTION is None
        )

        return True

    # Send other commands to NVIDIA.
    UNANSWERED = ("laptop", command, False)

    response, is_answered = wait_for(lambda: ask_jarvis(command))

    if is_answered:
        UNANSWERED = None

    speak(response)

    return True


# --------------------------------------------------
# CONTINUOUS CONVERSATION MODE
# --------------------------------------------------

def continuous_conversation():

    global TALKING_TO_PHONE, CUT_IN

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

    print("=" * 50)

    while True:

        try:

            command = listen()

            if not command:
                continue

            # Return to standby without resetting
            # the current conversation session.
            if is_sleep_command(command):

                TALKING_TO_PHONE = False

                speak(
                    "Going back to standby mode. "
                    "Say Hey JARVIS when you need me."
                )

                print(
                    "\nJARVIS is back in standby mode."
                )

                return True

            should_continue = process_command(
                command
            )

            if should_continue is False:

                return False

        except KeyboardInterrupt:
            raise

        except speaking.Interrupted:

            # It heard its name while it was working.
            if not CUT_IN:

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

def main():

    global VOICE_CHECK, PHONE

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
