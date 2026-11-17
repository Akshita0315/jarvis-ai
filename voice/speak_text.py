
import sys
import pyttsx3


def speak(text):
    engine = None

    try:
        text = text.strip()

        if not text:
            return

        engine = pyttsx3.init("sapi5")
        engine.setProperty("rate", 175)
        engine.setProperty("volume", 1.0)

        engine.say(text)
        engine.runAndWait()

    except Exception as error:
        print(f"TTS Error: {error}", file=sys.stderr)

    finally:
        if engine:
            engine.stop()


if __name__ == "__main__":
    text = sys.stdin.read()
    speak(text)
