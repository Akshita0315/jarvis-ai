"""The Windows matcher must agree with the cases it shares with the phone."""

import json
import unittest

from voice.command_grammar import SHARED, load_rules, match_command

CASES = json.loads((SHARED / "grammar_cases.json").read_text(encoding="utf-8"))


class CommandGrammarTest(unittest.TestCase):
    def test_shared_windows_cases(self):
        rules = load_rules("windows")

        for text, tool, *args in CASES["windows"]:
            with self.subTest(text):
                expected = (tool, args[0]) if tool else None
                self.assertEqual(match_command(text, rules), expected)


if __name__ == "__main__":
    unittest.main()
