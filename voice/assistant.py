
import speech_recognition as sr
import re
import requests
import sounddevice as sd
import subprocess
import sys
import numpy as np

from pathlib import Path
from collections import deque
from uuid import uuid4
from openwakeword.model import Model

# Import local computer-control functions
try:
    from . import phone_link, system_control
    from .speaker_check import Verdict, VoiceCheckError, load_check
except ImportError:
    import phone_link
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

# Keep one conversation session throughout the
# lifetime of the assistant process.
CURRENT_SESSION_ID = str(uuid4())

# Recognises the user's voice. None until they taught it with
# "python -m voice.speaker_check learn".
VOICE_CHECK = None

# The user's phone. None until it was linked with
# "python -m voice.phone_link pair".
PHONE = None

# Whether the user is talking to the phone. What they say then goes there until
# they name the laptop, ask for something only it can do, or say "sleep".
TALKING_TO_PHONE = False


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


def speak(text):

    if not text:
        return

    print(f"\nJARVIS: {text}")

    try:

        clean_text = as_spoken(text)

        if not clean_text:
            return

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

def listen_for_wake_word():

    print("\nLoading offline wake-word model...")

    try:

        model = Model(
            wakeword_models=["hey_jarvis"],
            inference_framework="onnx"
        )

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

                prediction = model.predict(audio_frame)

                score = float(
                    np.max(prediction["hey_jarvis"])
                )

                if score >= WAKE_THRESHOLD:

                    print("\nWake word detected!")

                    model.reset()

                    return True

    except KeyboardInterrupt:
        raise

    except Exception as error:

        print(f"Wake-word detection error: {error}")

        return False


# --------------------------------------------------
# AUTOMATIC SPEECH DETECTION
# --------------------------------------------------

def record():
    """Record until silence. None when nobody spoke."""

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

        for _ in range(5):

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

        ambient_noise = (
            np.mean(noise_levels)
            if noise_levels
            else 0
        )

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

    if VOICE_CHECK is None:
        return True

    verdict = VOICE_CHECK.judge(result, strict=strict)

    if verdict is Verdict.MATCH:
        return True

    print(f"Voice check: {verdict.value} ({result[0]:.2f})")

    if verdict is Verdict.UNSURE:

        speak(
            "I need to be sure it is you. Please say: yes, confirm."
            if strict
            else "I am not sure that was you. Please say it again."
        )

    # Anyone else is ignored without a word.
    return False


def is_yes_to_pending(command):

    return (
        system_control.PENDING_ACTION is not None
        and system_control.is_yes(command)
    )


def hear():
    """Listens once. Returns the user's words and how their voice scored."""

    print("\nListening for your command...")

    try:

        recorded_audio = record()

        if recorded_audio is None:
            return None

        # Before recognition, so that the speech of other people is
        # not sent to Google.
        result = VOICE_CHECK and VOICE_CHECK.score(recorded_audio)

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


def listen():

    heard = hear()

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

    heard = hear()

    if heard is None:
        return None

    command, result = heard

    return command, (
        VOICE_CHECK.judge(result, strict=True) is Verdict.MATCH
    )


def run_on_phone(command, follow_up=False):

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

        PHONE.run(
            command, speak, hear_for_phone, follow_up=follow_up
        )


# --------------------------------------------------
# SEND MESSAGE TO NVIDIA BACKEND
# --------------------------------------------------

def ask_jarvis(message):

    global CURRENT_SESSION_ID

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

        CURRENT_SESSION_ID = data.get(
            "session_id",
            CURRENT_SESSION_ID
        )

        print("Received response from backend.")

        print(
            f"Conversation session: {CURRENT_SESSION_ID}"
        )

        return data.get(
            "jarvis_response",
            "I received an empty response from my AI backend."
        )

    except requests.exceptions.HTTPError as error:

        print(f"Backend HTTP error: {error}")

        try:
            print("Backend details:", response.text)
        except Exception:
            pass

        return (
            "I encountered an error while processing "
            "your request."
        )

    except requests.exceptions.Timeout:

        print("Backend request timed out.")

        return (
            "My AI backend is taking too long to respond. "
            "Please try again."
        )

    except requests.exceptions.ConnectionError:

        print("Could not connect to backend.")

        return (
            "I cannot connect to my AI backend. "
            "Please make sure the server is running."
        )

    except requests.exceptions.RequestException as error:

        print(f"Backend connection error: {error}")

        return "I encountered a backend connection problem."

    except Exception as error:

        print(f"Unexpected error: {error}")

        return "Something went wrong while processing your request."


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
# PROCESS USER COMMAND
# --------------------------------------------------

def process_command(command):

    global TALKING_TO_PHONE

    if not command:
        return True

    command = command.strip()

    if not command:
        return True

    shutdown_commands = {

        "stop",
        "exit",
        "quit",
        "shutdown",
        "jarvis stop",
        "jarvis shutdown"

    }

    if normalize_command(command) in shutdown_commands:

        speak("Shutting down. Goodbye!")

        return False

    # A device that the user names always wins.
    place, command = phone_link.route(command)
    was_talking = TALKING_TO_PHONE

    if place is None:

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

        speak(local_response)

        return True

    # Send other commands to NVIDIA.
    response = ask_jarvis(command)

    speak(response)

    return True


# --------------------------------------------------
# CONTINUOUS CONVERSATION MODE
# --------------------------------------------------

def continuous_conversation():

    global TALKING_TO_PHONE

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

            speak(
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
