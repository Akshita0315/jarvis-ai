"""Checks shared/tools.json against what the phone, Claude and Windows all need."""

import json
import re
import unittest
from pathlib import Path

CATALOG = json.loads(
    (Path(__file__).parents[1] / "shared" / "tools.json").read_text(encoding="utf-8")
)
TOOLS = {tool["name"]: tool for tool in CATALOG["tools"]}


class ToolCatalogTest(unittest.TestCase):
    def test_names_are_unique_and_valid(self):
        self.assertEqual(len(TOOLS), len(CATALOG["tools"]))
        for name in TOOLS:
            self.assertRegex(name, r"^[a-z][a-z0-9_]{0,63}$")

    def test_every_tool_is_complete(self):
        for name, tool in TOOLS.items():
            with self.subTest(name):
                self.assertTrue(tool["description"].strip())
                self.assertTrue(tool["platforms"])
                self.assertLessEqual(
                    set(tool["platforms"]), {"android", "windows", "backend"}
                )
                # The phone's tier is enforced in Kotlin; confirm is Windows only.
                windows = "windows" in tool["platforms"]
                self.assertEqual("confirm" in tool, windows)
                if windows:
                    self.assertIn(tool["confirm"], {"never", "always"})
                self.assertEqual("tier" in tool, tool["platforms"] != ["windows"])
                if "tier" in tool:
                    self.assertIn(tool["tier"], {0, 1, 2})
                self.assertIn(tool["milestone"], set("abcdef"))
                self.assertIsInstance(tool["offline"], bool)

    def test_schemas_are_strict(self):
        for name, tool in TOOLS.items():
            with self.subTest(name):
                schema = tool["input_schema"]
                self.assertEqual(schema["type"], "object")
                self.assertIs(schema["additionalProperties"], False)
                self.assertLessEqual(
                    set(schema["required"]), set(schema["properties"])
                )
                for prop in schema["properties"].values():
                    self.assertTrue(prop["description"].strip())
                    if "pattern" in prop:
                        re.compile(prop["pattern"])

    def test_sensitive_tools_always_confirm(self):
        for name in ("create_file", "append_to_file", "delete_file"):
            self.assertEqual(TOOLS[name]["confirm"], "always", name)
        for name in (
            "place_call", "send_sms", "reply_to_notification", "open_url",
            "dismiss_notifications", "create_calendar_event", "tap_element",
            "type_text", "save_memory", "send_chat_message",
            "update_calendar_event", "share_file",
        ):
            self.assertEqual(TOOLS[name]["tier"], 2, name)


if __name__ == "__main__":
    unittest.main()
