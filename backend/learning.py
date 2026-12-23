"""What JARVIS learns from commands spoken to the laptop.

Each command is kept as an "episode" in MongoDB for 90 days: where it ran,
whether it worked and how long it took. The phone keeps its own episodes, on the
phone, because it has to work without this backend.

Set JARVIS_LEARNING=off in .env to keep nothing.
"""

import os
import re

from collections import Counter, defaultdict
from datetime import datetime, timedelta, timezone
from typing import Literal

from fastapi import APIRouter
from pydantic import BaseModel, Field

from database.connection import episodes_collection

router = APIRouter()

KEPT = timedelta(days=90)
CORRECTION_TIME = timedelta(minutes=10)
MOST_CORRECTIONS = 3
SIMILAR = 0.35


def is_on():
    return os.getenv("JARVIS_LEARNING", "on").strip().lower() != "off"


# --------------------------------------------------
# WHAT MAY BE KEPT
# --------------------------------------------------

# Such commands may hold the text of a message, so their words are not kept.
ABOUT_MESSAGE = re.compile(
    r"\b(?:message|text|tell(?!\s+me\b)|say|saying|reply|send|write|whatsapp"
    r"|sms|msg|remember|note|comment|post|caption|type)\b",
    re.IGNORECASE,
)

SECRET = re.compile(
    r"\b(?:o\W?t\W?p|pass\s?(?:word|code|phrase)|m?pin|cvv|verification"
    r"|card|account)\b|\bcode\b.*\d|\d.*\bcode\b|(?:\d\W?){9,}",
    re.IGNORECASE,
)


def safe_words(words: str):
    """The words, or nothing when they may hold a message or a secret."""

    if ABOUT_MESSAGE.search(words) or SECRET.search(words):
        return ""

    return words.strip()


# The phone understands the same corrections: Correction in Phrasing.kt.
CORRECTION = re.compile(
    r"\s*(?:(?:(?:no|nope|not that|wrong)[\s,.]+i\s+(?:meant|mean|said|wanted)"
    r"|i\s+meant)(?:\s+to\s+say)?[\s,:]+"
    r"|(?:no[\s,.]+)?(?:do|try)\s+(?:it|that)\s+(?:like\s+this|this\s+way)"
    r"[\s,:.]+)(?P<meant>.+?)[\s.!]*",
    re.IGNORECASE,
)


def likeness(one: str, other: str):
    """0 to 1: how many groups of three letters two texts share."""

    def parts(text):
        plain = f" {' '.join(re.findall(r'[^\W_]+', text.lower()))} "
        return {plain[at:at + 3] for at in range(len(plain) - 2)}

    a, b = parts(one), parts(other)

    return 2 * len(a & b) / (len(a) + len(b)) if a and b else 0.0


# --------------------------------------------------
# EPISODES
# --------------------------------------------------

class EpisodeRequest(BaseModel):
    words: str = Field(min_length=1, max_length=1000)
    place: Literal["laptop", "phone", "chat"]
    ok: bool
    ms: int = Field(ge=0)


@router.post("/episodes")
def save_episode(request: EpisodeRequest):

    if not is_on():
        return {"status": "off"}

    now = datetime.now(timezone.utc)

    correction = CORRECTION.fullmatch(request.words)

    if correction:

        last = episodes_collection.find_one(
            {"time": {"$gte": now - CORRECTION_TIME}},
            sort=[("time", -1)],
        )

        if last:
            episodes_collection.update_one(
                {"_id": last["_id"]},
                {"$set": {
                    "outcome": "corrected",
                    "correction": safe_words(correction["meant"]),
                }},
            )

    episodes_collection.insert_one({
        "time": now,
        "words": safe_words(request.words),
        "place": request.place,
        "outcome": "success" if request.ok else "failed",
        "ms": request.ms,
    })

    episodes_collection.delete_many({"time": {"$lt": now - KEPT}})

    return {"status": "success"}


@router.delete("/episodes")
def reset_learning():

    return {
        "status": "success",
        "deleted": episodes_collection.delete_many({}).deleted_count,
    }


def corrections_like(message: str):
    """Similar commands that the user corrected, for the system prompt."""

    if not is_on():
        return ""

    corrected = episodes_collection.find(
        {
            "outcome": "corrected",
            "words": {"$ne": ""},
            "correction": {"$ne": ""},
        },
        {"_id": 0, "words": 1, "correction": 1},
    ).sort("time", -1).limit(200)

    scored = [
        (likeness(message, one["words"]), one)
        for one in corrected
    ]

    best = sorted(
        (item for item in scored if item[0] >= SIMILAR),
        key=lambda item: -item[0],
    )

    return "\n".join(
        f'- By "{one["words"]}" the user meant "{one["correction"]}".'
        for _, one in best[:MOST_CORRECTIONS]
    )


# --------------------------------------------------
# WEEKLY SUMMARY
# --------------------------------------------------

def percentile(values, percent):

    ordered = sorted(values)

    return ordered[(len(ordered) * percent + 99) // 100 - 1]


@router.get("/learning/summary")
def summary():
    """The last seven days in numbers, without what was said."""

    since = datetime.now(timezone.utc) - timedelta(days=7)

    week = list(episodes_collection.find({"time": {"$gte": since}}))

    places = defaultdict(list)

    for episode in week:
        places[episode["place"]].append(episode)

    return {
        "commands": len(week),
        "corrected": sum(one["outcome"] == "corrected" for one in week),
        "places": {
            place: {
                "commands": len(found),
                "outcomes": dict(Counter(one["outcome"] for one in found)),
                "p50_ms": percentile([one["ms"] for one in found], 50),
                "p95_ms": percentile([one["ms"] for one in found], 95),
            }
            for place, found in places.items()
        },
    }
