"""Tells the backend how each command went. See backend/learning.py."""

import re
import threading
import time

import requests

EPISODES_URL = "http://127.0.0.1:8000/episodes"

# As CORRECTION in backend/learning.py.
CORRECTION = re.compile(
    r"\s*(?:(?:(?:no|nope|not that|wrong)[\s,.]+i\s+(?:meant|mean|said|wanted)"
    r"|i\s+meant)(?:\s+to\s+say)?[\s,:]+"
    r"|(?:no[\s,.]+)?(?:do|try)\s+(?:it|that)\s+(?:like\s+this|this\s+way)"
    r"[\s,:.]+)(?P<meant>.+?)[\s.!]*",
    re.IGNORECASE,
)


def meant(command):
    """What the user wants instead, in "no, I meant open notepad"."""

    found = CORRECTION.fullmatch(command)

    return found["meant"] if found else None


WENT_WRONG = re.compile(
    r"I couldn't|Unable to|Invalid|Operation failed|The file no longer"
    r"|.* was not found\.",
)


def worked(answer):
    """Whether an answer of system_control.py is not about a problem."""

    return not WENT_WRONG.match(answer)


def record(place, words, ok, started):
    """Never waits, and never disturbs JARVIS: the backend may not be running."""

    episode = {
        "place": place,
        "words": words[:1000],
        "ok": bool(ok),
        "ms": max(0, round((time.monotonic() - started) * 1000)),
    }

    def send():

        try:
            requests.post(EPISODES_URL, json=episode, timeout=10)
        except requests.exceptions.RequestException:
            pass

    threading.Thread(target=send, daemon=True).start()
