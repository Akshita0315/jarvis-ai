"""Matches phrases against shared/grammar.json, the list the phone also uses.

Only the slot types Windows commands need are implemented here. The phone's
matcher (mobile_app/lib/router/) has the rest. Both must agree with
shared/grammar_cases.json.
"""

import json
import re
from pathlib import Path

SHARED = Path(__file__).resolve().parents[1] / "shared"

SLOT = re.compile(r"\{(\w+):(\w+)\}")

# Slot type -> (pattern, function that turns the text into the argument)
SLOT_TYPES = {
    "text": (r"\S.*?", str),
    "verbatim": (r"\S.*", str),
    "domain": (
        r"(?:https?://)?[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/\S*?)?",
        lambda text: text if "://" in text else "https://" + text.lower(),
    ),
}


def load_rules(platform):
    grammar = json.loads((SHARED / "grammar.json").read_text(encoding="utf-8"))
    catalog = json.loads((SHARED / "tools.json").read_text(encoding="utf-8"))
    platforms = {tool["name"]: tool["platforms"] for tool in catalog["tools"]}

    before = "|".join(grammar["ignore_before"])
    after = "|".join(grammar["ignore_after"])
    rules = []

    for rule in grammar["rules"]:
        allowed = rule.get("platforms", platforms[rule["tool"]])

        if platform not in allowed:
            continue

        for phrase in rule["phrases"]:
            slots = dict(SLOT.findall(phrase))
            body = SLOT.sub(
                lambda m: f"(?P<{m[1]}>{SLOT_TYPES[m[2]][0]})", phrase
            )
            pattern = re.compile(
                rf"\s*(?:(?:{before})[\s,]+)*(?:{body})"
                rf"(?:[\s,]+(?:{after}))*[\s.!?,]*".replace(" ", r"\s+")
                .replace(r"\s+?", r"\s*"),
                re.IGNORECASE,
            )
            rules.append((rule["tool"], rule.get("args", {}), slots, pattern))

    return rules


def match_command(text, rules):
    """Return (tool, args), or None when no rule matches."""
    text = text.replace("\u2019", "'")

    for tool, fixed_args, slots, pattern in rules:
        match = pattern.fullmatch(text)

        if match:
            args = dict(fixed_args)

            for slot, slot_type in slots.items():
                args[slot] = SLOT_TYPES[slot_type][1](match[slot])

            return tool, args

    return None
