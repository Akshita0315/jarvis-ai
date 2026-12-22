"""What the Windows assistant does with local commands. Nothing real is opened."""

import tempfile
import unittest
from pathlib import Path
from unittest import mock

from voice import system_control as sc


class SystemControlTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        self.managed = self.home / "JARVIS Files"
        for name in ("Desktop", "Documents", "Downloads"):
            (self.home / name).mkdir()
        (self.home / "Documents" / "Report Final.pdf").touch()
        (self.home / "Downloads" / "rock and roll.mp3").touch()

        self.opened = []
        folders = {
            "downloads": self.home / "Downloads",
            "jarvis files": self.managed,
        }
        for patch in (
            mock.patch.object(sc, "HOME", self.home),
            mock.patch.object(sc, "MANAGED_FOLDER", self.managed),
            mock.patch.object(sc, "FOLDER_PATHS", folders),
            mock.patch.object(sc, "PENDING_ACTION", None),
            mock.patch.object(sc.subprocess, "Popen", lambda a: self.opened.append(a[0])),
            mock.patch.object(sc.webbrowser, "open", self.opened.append),
            mock.patch.object(
                sc.os, "startfile", lambda p: self.opened.append(Path(p).name),
                create=True,
            ),
            mock.patch("builtins.print"),
        ):
            patch.start()
            self.addCleanup(patch.stop)

    def say(self, text):
        self.opened.clear()
        return sc.handle_local_command(text)

    def assert_opens(self, text, target):
        self.assertIsNotNone(self.say(text), text)
        self.assertEqual(self.opened, [target], text)

    def test_open(self):
        self.assert_opens("open notepad", "notepad.exe")
        self.assert_opens("Open YouTube", "https://www.youtube.com")
        self.assert_opens("open downloads", "Downloads")
        self.assert_opens("open report final.pdf", "Report Final.pdf")
        self.assert_opens("open report final dot pdf", "Report Final.pdf")
        self.assert_opens("open file report", "Report Final.pdf")
        self.assert_opens("open rock and roll", "rock and roll.mp3")
        self.assert_opens("open website youtube", "https://www.youtube.com")
        self.assert_opens("open folder downloads", "Downloads")
        self.assertIn("don't know", self.say("open folder nonsense"))

    def test_every_windows_tool_has_a_handler(self):
        self.assertEqual({rule[0] for rule in sc.RULES}, set(sc.TOOLS))

    def test_search(self):
        url = "https://www.google.com/search?q="
        self.assert_opens("google maps is great", url + "maps+is+great")
        self.assert_opens("search web for Red Pandas", url + "Red+Pandas")
        self.assert_opens("search google for cats", url + "cats")
        self.assert_opens("search cats", url + "cats")
        self.assert_opens("search for cats", url + "cats")

    def test_find_files(self):
        for prefix in (
            "find files", "find file", "search files for", "search file for",
            "search for file",
        ):
            self.assertIn("Report Final.pdf", self.say(f"{prefix} report"))
            self.assertEqual(self.opened, [])

    def test_file_changes_wait_for_confirmation(self):
        path = self.managed / "shopping.txt"

        self.assertIn("Say confirm", self.say("create file shopping"))
        self.assertFalse(path.exists())
        self.say("confirm")
        self.assertTrue(path.exists())

        self.say("write to file shopping.txt: Milk: 2 litres, please!")
        self.assertEqual(path.read_text(), "")
        self.say("go ahead")
        self.assertEqual(path.read_text(), "Milk: 2 litres, please!\n")

        self.say("delete file shopping")
        self.say("cancel")
        self.assertIn("no pending action", self.say("confirm"))
        self.assertTrue(path.exists())
        self.say("delete file shopping")
        self.say("yes")
        self.assertFalse(path.exists())

    def test_asks_for_missing_details(self):
        self.assertIn("Which file", self.say("delete file"))
        self.assertIn("What filename", self.say("create file"))
        self.assertIn("What filename", self.say("create note file"))
        self.assertIn("Use this format", self.say("write to file shopping hello"))

    def test_everything_else_goes_to_the_llm(self):
        for text in ("", "what is the weather", "no", "turn on the flashlight"):
            self.assertIsNone(self.say(text), text)


if __name__ == "__main__":
    unittest.main()
