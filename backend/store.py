"""Conversation history and memories, shared by /chat and the phone API."""

import re

from datetime import datetime, timezone

from database.connection import (
    messages_collection,
    conversations_collection,
    memories_collection,
)

HISTORY_LIMIT = 20
MEMORY_LIMIT = 30

DEFAULT_USER_ID = "default"


# --------------------------------------------------
# MEMORIES
# --------------------------------------------------

def remember(content: str):
    """Save a memory once. Returns its id and whether it is new."""

    memory = {
        "user_id": DEFAULT_USER_ID,
        "content": content,
    }

    existing = memories_collection.find_one(memory)

    if existing:
        return existing["_id"], False

    result = memories_collection.insert_one({
        **memory,
        "created_at": datetime.now(timezone.utc),
    })

    return result.inserted_id, True


def get_memories(limit: int = MEMORY_LIMIT):
    """The text of the newest memories, newest first."""

    saved_memories = (
        memories_collection.find(
            {"user_id": DEFAULT_USER_ID},
            {"_id": 0, "content": 1},
        )
        .sort("created_at", -1)
        .limit(limit)
    )

    return [
        memory["content"]
        for memory in saved_memories
        if memory.get("content")
    ]


def search_memories(query: str):
    """Memories that share a word with the query, best match first."""

    def words(text):
        return set(re.findall(r"\w{3,}", text.lower()))

    wanted = words(query)
    scored = [
        (len(wanted & words(memory)), memory)
        for memory in get_memories(limit=500)
    ]

    matches = [item for item in scored if item[0]]
    matches.sort(key=lambda item: -item[0])

    return [memory for _, memory in matches[:20]]


# --------------------------------------------------
# CONVERSATIONS
# --------------------------------------------------

def get_conversation_history(session_id: str):

    previous_messages = list(
        messages_collection.find(
            {"session_id": session_id},
            {
                "_id": 1,
                "role": 1,
                "content": 1,
                "created_at": 1,
            },
        )
        .sort([
            ("created_at", -1),
            ("_id", -1),
        ])
        .limit(HISTORY_LIMIT)
    )

    previous_messages.reverse()

    conversation_history = []

    for message in previous_messages:

        role = message.get("role")

        if role == "user":
            api_role = "user"

        elif role in ("model", "assistant"):
            api_role = "assistant"

        else:
            continue

        content = message.get("content")

        if not isinstance(content, str) or not content.strip():
            continue

        conversation_history.append({
            "role": api_role,
            "content": content,
        })

    return conversation_history


def save_conversation(
    session_id: str,
    user_message: str,
    assistant_reply: str
):

    now = datetime.now(timezone.utc)

    messages_collection.insert_many([
        {
            "session_id": session_id,
            "role": "user",
            "content": user_message,
            "created_at": now,
        },
        {
            "session_id": session_id,
            "role": "model",
            "content": assistant_reply,
            "created_at": now,
        },
    ])

    conversations_collection.update_one(
        {"session_id": session_id},
        {
            "$set": {
                "last_activity": now,
            },
            "$setOnInsert": {
                "created_at": now,
            },
        },
        upsert=True,
    )
