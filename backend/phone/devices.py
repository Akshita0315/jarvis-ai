"""Which phones may use the phone API.

Add a phone by typing a one-time code from this PC into the app:

    python -m backend.phone.devices pair
    python -m backend.phone.devices list
    python -m backend.phone.devices revoke <id>

Only hashes of codes and tokens are stored. Tokens change as they are used: a
phone gets a new one after an hour, and its first use ends the old one. A
stolen copy therefore stops working soon.
"""

import hashlib
import secrets
import sys
import time

from bson import ObjectId

from database.connection import pairing_collection, phones_collection

CODE_LASTS = 10 * 60
MAX_WRONG_CODES = 5
TOKEN_LASTS = 30 * 24 * 3600
ROTATE_AFTER = 3600

# How long a new token may be on its way before another one is sent.
DELIVERY_TIME = 60

# Without letters and digits that look alike.
CODE_LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"


def _hash(secret):
    return hashlib.sha256(secret.encode("utf-8")).hexdigest()


def _new_token():
    token = secrets.token_urlsafe(32)
    return token, {"hash": _hash(token), "created_at": time.time()}


# --------------------------------------------------
# PAIRING
# --------------------------------------------------

def new_pairing_code():
    """A code that adds one phone. It replaces any earlier code."""

    code = "".join(secrets.choice(CODE_LETTERS) for _ in range(8))

    pairing_collection.delete_many({})
    pairing_collection.insert_one({
        "hash": _hash(code),
        "expires_at": time.time() + CODE_LASTS,
        "tries_left": MAX_WRONG_CODES,
    })

    return code


def pair(code, name):
    """Return a token for a new phone, or None when the code is not valid."""

    code = "".join(letter for letter in code.upper() if letter.isalnum())

    # Finding and deleting are one step, so a code cannot be used twice.
    used = pairing_collection.find_one_and_delete({
        "hash": _hash(code),
        "expires_at": {"$gt": time.time()},
        "tries_left": {"$gt": 0},
    })

    if not used:
        pairing_collection.update_many({}, {"$inc": {"tries_left": -1}})
        return None

    token, saved = _new_token()

    phones_collection.insert_one({
        "name": name,
        "paired_at": time.time(),
        "tokens": [saved],
    })

    return token


# --------------------------------------------------
# TOKENS
# --------------------------------------------------

def authenticate(token):
    """Return (phone id, new token or None), or None when it is not valid."""

    wanted = _hash(token)
    phone = phones_collection.find_one({"tokens.hash": wanted})

    if not phone:
        return None

    now = time.time()
    tokens = phone["tokens"]
    position = [saved["hash"] for saved in tokens].index(wanted)
    used, newest = tokens[position], tokens[-1]

    if now - used["created_at"] > TOKEN_LASTS:
        return None

    # Using a token proves it arrived, so the ones before it end here.
    keep = tokens[position:]
    new_token = None

    if used is newest:
        is_due = now - used["created_at"] > ROTATE_AFTER
    else:
        is_due = now - newest["created_at"] > DELIVERY_TIME

    if is_due:
        new_token, saved = _new_token()
        keep = [used, saved]

    if keep != tokens:
        # Matching the old list lets only one of two requests at once win.
        result = phones_collection.update_one(
            {"_id": phone["_id"], "tokens": tokens},
            {"$set": {"tokens": keep}},
        )

        if result.modified_count == 0:
            new_token = None

    return str(phone["_id"]), new_token


def revoke(phone_id):
    if not ObjectId.is_valid(phone_id):
        return False

    return phones_collection.delete_one(
        {"_id": ObjectId(phone_id)}
    ).deleted_count == 1


# --------------------------------------------------
# COMMAND LINE
# --------------------------------------------------

def main(arguments):
    command = arguments[0] if arguments else ""

    if command == "pair":
        code = new_pairing_code()
        print(f"Type this code in the JARVIS app: {code[:4]}-{code[4:]}")
        print("It works once, for 10 minutes.")

    elif command == "list":
        for phone in phones_collection.find():
            used = time.strftime(
                "%d %b %Y %H:%M",
                time.localtime(phone["tokens"][-1]["created_at"]),
            )
            print(f"{phone['_id']}  {phone['name']}  last new token {used}")

    elif command == "revoke" and len(arguments) == 2:
        print("Removed." if revoke(arguments[1]) else "No phone has that id.")

    else:
        print(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
