"""Sends commands from this laptop to the user's own phone, from anywhere.

A command travels through Firebase Cloud Messaging, and the phone leaves its
answers in the Firebase Realtime Database of the same project. Both are
encrypted here and on the phone, so Google cannot read them. The phone's own
rules decide what happens there: this file only passes on words.

    python -m voice.phone_link pair <google-services.json> <service-account.json>
    python -m voice.phone_link test
    python -m voice.phone_link unpair

docs/phone-link.md explains how to get the two files.
"""

import argparse
import base64
import hashlib
import hmac
import json
import platform
import re
import secrets
import threading
import time
from pathlib import Path

import requests
from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

try:
    from .speaker_check import _protect, _unprotect
    from .speaking import Interrupted
except ImportError:
    from speaker_check import _protect, _unprotect
    from speaking import Interrupted

LINK_FILE = Path(__file__).with_name("private") / "phone_link.bin"
PHONE_APP = "com.jarvis.jarvis_mobile"

SCOPES = [
    "https://www.googleapis.com/auth/firebase.messaging",
    "https://www.googleapis.com/auth/firebase.database",
    "https://www.googleapis.com/auth/userinfo.email",
]

# Seconds. The phone has its own, stricter limits.
FIRST_ANSWER = 15
NEXT_ANSWER = 100

# The phone stops scrolling by itself after this time.
LONGEST_SCROLLING = 30 * 60
# Worth a line on the screen, to see where the time goes.
SLOW = 5
CONFIRM = 15
POLL = 0.1

# Firebase takes messages of up to 4 KB.
LONGEST = 3500


class PhoneLinkError(Exception):
    """The message is written to be spoken."""


# --------------------------------------------------
# WHICH DEVICE
# --------------------------------------------------

_PHONE = re.compile(
    r"[\s,]*\b(?:on|in|from|with|using|through|via)\s+(?:my|the)\s+"
    r"(?:phone|mobile)\b(?!\s+(?:number|bill|case|book|company|call))[\s,]*",
    re.IGNORECASE,
)
_LAPTOP = re.compile(
    r"[\s,]*\b(?:on|in|from|with|using)\s+(?:my|the|this)\s+"
    r"(?:laptop|computer|pc)\b[\s,]*",
    re.IGNORECASE,
)
# "Open WhatsApp on phone". Not in a message, which may say where someone is.
_SHORT = {
    place: re.compile(
        rf"(?!\s*(?:message|text|send|tell|reply|ask)\b).+?\s(?:on|in)\s+(?:{name})"
        r"[\s.!?,]*", re.IGNORECASE,
    )
    for place, name in (("phone", "phone|mobile"), ("laptop", "laptop|computer|pc"))
}
_ABOUT_PHONE = re.compile(
    r"\s*(?:search|find|look)\b.*\bmy (?:phone|mobile)\b"
    r"|.*\bmy (?:phone|mobile)(?:'s|’s| is| has)?\s+"
    r"(?:battery|charging|charge|status|storage)\b"
    r"|\s*(?:is|does|how much|what)\b(?=.*\bmy (?:phone|mobile)\b)"
    r"(?=.*\b(?:battery|charging|charge)\b).*",
    re.IGNORECASE,
)


# "Find my resume on my phone" is about what is on it, not the web.
_SEARCH = re.compile(
    r"\s*(?:search for|search|find|look for)\s+"
    r"(?!(?:the\s+)?(?:web|google|internet|online)\b)(.+)",
    re.IGNORECASE,
)
_IN_APP = re.compile(r"\b(?:in|on)\s+\S+\s*$", re.IGNORECASE)


def _as_search(words):
    found = _SEARCH.fullmatch(words)

    if found is None or _IN_APP.search(words):
        return words

    return f"search my phone for {found[1]}"


# What follows "on my phone" in "open WhatsApp on my phone and message Ravi".
_MORE = re.compile(r"(?:and|then|saying|that says|to say)\b", re.IGNORECASE)
_IN_MESSAGE = re.compile(r"\b(?:saying|says|say|that|tell)\b", re.IGNORECASE)

# What this laptop cannot do, so nobody has to say "on my phone" for it.
_ONLY_PHONE = re.compile(
    r"\s*(?:(?:hey |ok )?jarvis[\s,]+|please\s+|(?:can|could|will) you\s+"
    r"|i want you to\s+|i want to\s+)*(?:"
    r"(?:call|dial|ring up)\s+(?!(?:me|it|this|that|him|her|them)\b)\S"
    r"|make a (?:phone )?call\b"
    r"|(?:message|text)\s+(?!(?:me|it|this|that|file|editor)\b)\S"
    r"|send\s+(?:an?\s+)?(?:sms|text|message)\b"
    r"|(?:turn|switch|put)\b.*\b(?:torch|flash ?light)\b"
    r"|(?:start |begin |keep (?:on )?|stop |continue |auto ?)?scroll(?:ing)?\b"
    r"|(?:(?:ok|okay|now|so)[\s,]+)*(?:open|play|show|start|go to)\b.*\breels\b"
    r"|(?:read|check|show|any)\b.*\b(?:notifications|sms)\b"
    r"|(?!search\b|google\b).*\bwhats ?app\b)",
    re.IGNORECASE,
)


def only_phone(command):
    """Whether only a phone can do this: calls, messages, the torch."""

    return _ONLY_PHONE.match(command) is not None


def route(command):
    """Return ("phone", "laptop" or None, the words without the device's name).

    None means that the user named no device.
    """

    # Elsewhere, "on my phone" may be what a message or question is about.
    for place, pattern in (("phone", _PHONE), ("laptop", _LAPTOP)):
        for found in pattern.finditer(command):
            before = command[:found.start()].strip()
            after = command[found.end():].strip(" .!?,")
            goes_on = _MORE.match(after) and not _IN_MESSAGE.search(before)
            if not before or not after or goes_on:
                words = f"{before} {after}".strip() or command
                return place, _as_search(words) if place == "phone" else words

    for place, pattern in _SHORT.items():
        if pattern.fullmatch(command) and not _IN_MESSAGE.search(command):
            words = re.sub(r"\s(?:on|in)\s+\w+[\s.!?,]*$", "", command)
            return place, _as_search(words) if place == "phone" else words

    if _ABOUT_PHONE.match(command):
        return "phone", re.sub(
            r"\bmy (?:phone|mobile)(?:'s|’s)\s", "my ", command,
            flags=re.IGNORECASE,
        )

    return None, command


# --------------------------------------------------
# ENCRYPTION
# --------------------------------------------------

class Keys:
    """The phone's Envelope.kt does the same. See shared/link_cases.json."""

    def __init__(self, secret):
        self.to_phone = self._derive(secret, b"jarvis to phone")
        self.to_laptop = self._derive(secret, b"jarvis to laptop")
        self.box = self._derive(secret, b"jarvis box").hex()

    @staticmethod
    def _derive(secret, name):
        if len(secret) != 32:
            raise ValueError("The secret must have 32 bytes.")
        return hmac.new(secret, name, hashlib.sha256).digest()


def _encode(data):
    return base64.urlsafe_b64encode(data).decode().rstrip("=")


def _decode(text):
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def seal(key, message, nonce=None):
    nonce = nonce or secrets.token_bytes(12)
    data = json.dumps(message).encode()
    return _encode(nonce + AESGCM(key).encrypt(nonce, data, None))


def unseal(key, text):
    """None for anything that was not sealed with this key."""

    try:
        sealed = _decode(text)
        return json.loads(AESGCM(key).decrypt(sealed[:12], sealed[12:], None))
    except (InvalidTag, ValueError, TypeError):
        return None


# --------------------------------------------------
# FIREBASE
# --------------------------------------------------

class Firebase:
    def __init__(self, account, database):
        from google.auth.transport.requests import AuthorizedSession
        from google.oauth2.service_account import Credentials

        self._session = AuthorizedSession(
            Credentials.from_service_account_info(account, scopes=SCOPES)
        )
        self._project = account["project_id"]
        self._database = database.rstrip("/")

    def _request(self, method, url, **more):
        """Tries twice: Google closes a connection that was not used for a while,
        and an answer sometimes gets lost.

        The phone takes the same message only once, so a copy does no harm.
        """

        try:
            return self._session.request(method, url, timeout=8, **more)
        except (requests.ConnectionError, requests.Timeout):
            return self._session.request(method, url, timeout=15, **more)

    def push(self, token, text):
        """False when the phone has a new address."""

        response = self._request(
            "POST",
            "https://fcm.googleapis.com/v1/projects/"
            f"{self._project}/messages:send",
            json={"message": {
                "token": token,
                "data": {"m": text},
                "android": {"priority": "HIGH", "ttl": "20s"},
            }},
        )
        if response.status_code == 404:
            return False
        response.raise_for_status()
        return True

    def read(self, path):
        response = self._request("GET", f"{self._database}/boxes/{path}.json")
        response.raise_for_status()
        return response.json() or {}

    def delete(self, path):
        self._request("DELETE", f"{self._database}/boxes/{path}.json")


# --------------------------------------------------
# COMMANDS
# --------------------------------------------------

class PhoneLink:
    def __init__(self, saved, firebase=None):
        self._saved = saved
        self._keys = Keys(_decode(saved["secret"]))
        self._firebase = firebase or Firebase(
            saved["account"], saved["database"])
        self._last_time = 0
        self._scrolls_until = 0
        self._cleaning = None

    @property
    def is_scrolling(self):
        """Whether the phone scrolls on until the user says stop. It may have
        stopped since, for example because the user left the app."""

        return time.monotonic() < self._scrolls_until

    def run(
        self, words, speak, hear, follow_up=False, ask=None,
        is_interrupted=lambda: False,
    ):
        """Has the phone carry out a command and speaks for it.

        Returns whether the phone took the command and answered it.

        follow_up: the last command was for the phone too, so this one may go
        on from it or answer its question.

        hear() listens once. It returns the words and whether they were surely
        the user's voice, or None when the user said nothing.

        speak() returns true when the user cut in. ask() speaks what must not
        be cut short: questions that need a yes. is_interrupted() is asked
        while the phone works. After an interruption nothing more happens on
        the phone for this command, and Interrupted is raised.
        """

        try:
            self._run(words, speak, hear, follow_up, ask or speak, is_interrupted)
            return True
        except Interrupted:
            raise
        except PhoneLinkError as error:
            speak(str(error))
        except (requests.RequestException, OSError) as error:
            print(f"Phone link error: {type(error).__name__}")
            speak("I could not reach your phone. Check the internet.")
        except Exception as error:
            # google-auth has its own errors, for a deleted key for example.
            print(f"Phone link error: {type(error).__name__}")
            speak("The link to your phone did not work.")
        return False

    def _run(self, words, speak, hear, follow_up, ask, is_interrupted):
        command = secrets.token_hex(12)
        self._send(command, "command", words=words, follow_up=follow_up)

        try:
            for part in self._parts(command, is_interrupted):
                kind = part["type"]
                text = part.get("text", "")

                if kind == "reply":
                    self._scrolls_until = (
                        time.monotonic() + LONGEST_SCROLLING
                        if part.get("scrolling") else 0
                    )
                    speak(text)
                    return
                if kind == "say":
                    if speak(text):
                        raise Interrupted
                elif kind == "tap":
                    ask(text)
                elif kind == "ask":
                    speak(text)
                    # Once more, if the first try was not heard well.
                    heard = hear() or hear()
                    self._send(command, "answer", words=heard[0] if heard else "")
                elif kind == "confirm":
                    ask(text)
                    self._send(command, "read")
                    self._until = time.monotonic() + CONFIRM
                    self._answer(command, ask, hear)
                elif kind == "again":
                    if text:
                        ask(text)
                    self._answer(command, ask, hear)
        except BaseException:
            # Nothing may go on there that nobody listens to here.
            self._send(command, "end")
            raise
        finally:
            # Nobody should have to wait for the cleaning up.
            self._cleaning = threading.Thread(
                target=self._forget, args=(command,))
            self._cleaning.start()

    def _forget(self, command):
        try:
            self._firebase.delete(f"{self._keys.box}/{command}")
        except requests.RequestException as error:
            # It is encrypted, and the command itself is done.
            print(f"Phone link: could not clean up ({type(error).__name__})")

    def _answer(self, command, speak, hear):
        """Passes on the user's yes or no. In doubt, asks once more first."""

        asked_again = False

        while time.monotonic() < self._until:
            heard = hear()
            if heard is None:
                continue

            words, sure = heard
            is_yes = re.match(r"\s*(?:yes|yeah|yep)\b", words, re.IGNORECASE)

            if is_yes and not sure and not asked_again:
                asked_again = True
                speak("I need to be sure it is you. Say it again.")
                continue

            # The phone decides whether these words are a yes.
            self._send(command, "answer", words=words, sure=sure)
            return

    def _parts(self, command, is_interrupted):
        number = 1
        problem = None
        patience = FIRST_ANSWER
        since = time.monotonic()

        while time.monotonic() - since < patience:
            if is_interrupted():
                raise Interrupted

            try:
                parts = self._firebase.read(f"{self._keys.box}/{command}")
                problem = None
            except (requests.ConnectionError, requests.Timeout) as error:
                # The phone goes on meanwhile, so look again.
                problem = error
                time.sleep(POLL)
                continue

            text = parts.get(f"r{number}")

            if text is None:
                time.sleep(POLL)
                continue

            part = unseal(self._keys.to_laptop, text)
            if (
                part is None or part.get("command") != command
                or part.get("part") != number
            ):
                raise PhoneLinkError("I got an answer that is not from your phone.")

            number += 1
            patience = NEXT_ANSWER
            waited = time.monotonic() - since
            if waited > SLOW:
                print(f"(Your phone took {waited:.0f} seconds.)")
            yield part
            since = time.monotonic()

        if problem is not None:
            raise problem

        raise PhoneLinkError(
            "Your phone did not answer. Check its internet, "
            "and open JARVIS on it once."
            if number == 1 else "Your phone stopped answering."
        )

    def _send(self, command, kind, **more):
        # Always later than the one before: the phone takes each time only once.
        self._last_time = max(int(time.time() * 1000), self._last_time + 1)
        text = seal(self._keys.to_phone, {
            "command": command, "type": kind, "time": self._last_time, **more,
        })
        if len(text) > LONGEST:
            raise PhoneLinkError("That is too long to send to your phone.")

        if not self._firebase.push(self._saved["token"], text):
            self._find_phone()
            if not self._firebase.push(self._saved["token"], text):
                raise PhoneLinkError(
                    "Your phone is no longer linked. Please link it again.")

    def _find_phone(self):
        """Android sometimes gives the phone a new address, which it leaves here."""

        found = [
            unseal(self._keys.to_laptop, text)
            for text in self._firebase.read(f"{self._keys.box}/address").values()
        ]
        found = [message for message in found if message and "token" in message]
        if found:
            newest = max(found, key=lambda message: message["time"])
            self._saved["token"] = newest["token"]
            save_link(self._saved)


# --------------------------------------------------
# WHAT IS SAVED
# --------------------------------------------------

def load_link():
    """None when no phone is linked."""

    if not LINK_FILE.exists():
        return None
    try:
        return PhoneLink(json.loads(_unprotect(LINK_FILE.read_bytes())))
    except Exception as error:
        raise PhoneLinkError(
            "I cannot read the link to your phone. Please link it again."
        ) from error


def save_link(saved):
    LINK_FILE.parent.mkdir(exist_ok=True)
    new = LINK_FILE.with_suffix(".new")
    new.write_bytes(_protect(json.dumps(saved).encode()))
    new.replace(LINK_FILE)


# --------------------------------------------------
# PAIRING
# --------------------------------------------------

def app_settings(services):
    """What the phone needs from google-services.json. None of it is secret."""

    for client in services["client"]:
        info = client["client_info"]
        if info["android_client_info"]["package_name"] == PHONE_APP:
            return {
                "project": services["project_info"]["project_id"],
                "sender": services["project_info"]["project_number"],
                "app": info["mobilesdk_app_id"],
                "key": client["api_key"][0]["current_key"],
            }

    raise SystemExit(f"That file is not for the app {PHONE_APP}.")


def show_code(text, done):
    """Shows the QR code in a window until done() is true. It is never saved."""

    import tkinter

    import segno

    code = segno.make(text, error="l", micro=False)
    window = tkinter.Tk()
    window.title("JARVIS: scan this with your phone")
    window.geometry("+40+0")
    rows = list(code.matrix_iter(scale=1, border=4))
    # The title bar and the taskbar need room too, or the code is cut off.
    size = max(3, (window.winfo_screenheight() - 140) // len(rows))
    canvas = tkinter.Canvas(
        window, width=len(rows) * size, height=len(rows) * size,
        background="white", highlightthickness=0)
    canvas.pack()

    for y, row in enumerate(rows):
        for x, dark in enumerate(row):
            if dark:
                canvas.create_rectangle(
                    x * size, y * size, (x + 1) * size, (y + 1) * size,
                    fill="black", width=0)

    closed = []

    def look():
        if done():
            closed.append(True)
            window.destroy()
        else:
            window.after(1000, look)

    window.after(1000, look)
    window.mainloop()
    return bool(closed)


def pair(services_file, account_file):
    services = json.loads(Path(services_file).read_text(encoding="utf-8"))
    account = json.loads(Path(account_file).read_text(encoding="utf-8"))
    settings = app_settings(services)

    if account.get("project_id") != settings["project"]:
        raise SystemExit("The two files are from different Firebase projects.")

    database = services["project_info"].get("firebase_url") or input(
        "Address of the Realtime Database (https://...): ").strip()
    firebase = Firebase(account, database)
    secret = secrets.token_bytes(32)
    keys = Keys(secret)
    firebase.read(f"{keys.box}/pair")  # Fails now rather than after the scan.

    found = []

    def phone_answered():
        text = firebase.read(f"{keys.box}/pair").get("r1")
        message = text and unseal(keys.to_laptop, text)
        if message:
            found.append(message)
        return bool(message)

    print("On your phone: JARVIS, Safety, Link a laptop. Then scan the code.")
    code = json.dumps({
        "jarvis": 1, "secret": _encode(secret), "database": database,
        "name": platform.node(), **settings,
    }, separators=(",", ":"))

    if not show_code(code, phone_answered):
        raise SystemExit("Nothing was linked.")

    save_link({
        "secret": _encode(secret), "database": database,
        "account": account, "token": found[0]["token"],
    })
    firebase.delete(f"{keys.box}/pair")
    print("Your phone is linked. Try: python -m voice.phone_link test")
    print("Now delete the two downloaded files. A copy is kept here, encrypted.")


def test():
    link = load_link()
    if link is None:
        raise SystemExit("No phone is linked yet.")
    link.run("battery", speak=print, hear=lambda: None)


def unpair():
    LINK_FILE.unlink(missing_ok=True)
    print("This laptop can no longer reach your phone.")
    print("On the phone, also choose Unlink in Safety.")


def main():
    parser = argparse.ArgumentParser(prog="python -m voice.phone_link")
    commands = parser.add_subparsers(dest="command", required=True)
    pairing = commands.add_parser("pair")
    pairing.add_argument("services", help="google-services.json")
    pairing.add_argument("account", help="the service account's key file")
    commands.add_parser("test")
    commands.add_parser("unpair")
    options = parser.parse_args()

    if options.command == "pair":
        pair(options.services, options.account)
    elif options.command == "test":
        test()
    else:
        unpair()


if __name__ == "__main__":
    main()
