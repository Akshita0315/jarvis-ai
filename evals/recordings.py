"""Your own spoken commands, to measure how well JARVIS hears you.

    python -m evals.recordings add            read the commands aloud
    python -m evals.recordings add --other    somebody else reads them
    python -m evals.recordings list
    python -m evals.recordings forget         delete all of them

JARVIS itself never keeps sound. These are the one exception, made only when you
run this. They stay in voice/private/evals/ on this laptop, encrypted by Windows
for your account, and git ignores them. Ask others before you record them.
"""

import argparse
import base64
import hashlib
import json
from pathlib import Path

import numpy as np

from voice import speaker_check
from voice.speaker_check import Verdict

FOLDER = Path(speaker_check.__file__).with_name("private") / "evals"


def path_for(say, who):
    return FOLDER / f"{who}-{hashlib.sha256(say.encode()).hexdigest()[:12]}.bin"


def save(say, who, sound):
    FOLDER.mkdir(parents=True, exist_ok=True)
    path_for(say, who).write_bytes(speaker_check._protect(json.dumps({
        "say": say,
        "sound": base64.b64encode(sound.astype(np.int16).tobytes()).decode(),
    }).encode()))


def load(who):
    for path in sorted(FOLDER.glob(f"{who}-*.bin")):
        one = json.loads(speaker_check._unprotect(path.read_bytes()))
        yield {
            "say": one["say"],
            "sound": np.frombuffer(base64.b64decode(one["sound"]), np.int16),
        }


def add(who):
    from evals.replay import load_commands
    from voice.assistant import record

    missing = [say for say, *_ in load_commands() if not path_for(say, who).exists()]
    print(f"{len(missing)} commands to read. Press Ctrl+C to stop; what you "
          "recorded is kept, and next time you go on from there.")

    try:
        for number, say in enumerate(missing, 1):
            sound = None
            while sound is None:
                input(f"\n{number}/{len(missing)}  Press Enter, then say:"
                      f"\n\n    {say}\n")
                sound = record()
                if sound is None:
                    print("I did not hear anything. Let us try that one again.")
            save(say, who, np.asarray(sound).reshape(-1))
    except KeyboardInterrupt:
        pass

    print("\nNow run: python -m evals.replay mine")


def voice_report(check=None):
    """How often the voice check is wrong, from the recordings."""

    check = check or speaker_check.load_check()

    if check is None:
        return "JARVIS has not learned your voice yet."

    lines = []

    for who, wrong, text in (
        ("me", lambda verdict: verdict is not Verdict.MATCH, "Your voice was refused"),
        ("other", lambda verdict: verdict is Verdict.MATCH, "Another voice was accepted"),
    ):
        scores = [check.score(one["sound"]) for one in load(who)]

        if not scores:
            lines.append(f"{text}: not known, no recordings.")
            continue

        for strict, what in ((False, "for a command"), (True, "for a yes")):
            count = sum(wrong(check.judge(s, strict=strict)) for s in scores)
            lines.append(f"{text} {what}: {count} of {len(scores)}.")

    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("action", choices=["add", "list", "forget"])
    parser.add_argument("--other", action="store_true")
    options = parser.parse_args()

    if options.action == "add":
        add("other" if options.other else "me")
        return

    files = sorted(FOLDER.glob("me-*.bin")) + sorted(FOLDER.glob("other-*.bin"))

    if options.action == "list":
        print(f"Yours: {sum(f.name.startswith('me-') for f in files)}, "
              f"others: {sum(f.name.startswith('other-') for f in files)}.")
        return

    for file in files:
        file.unlink()

    print(f"Deleted {len(files)} recordings.")


if __name__ == "__main__":
    main()
