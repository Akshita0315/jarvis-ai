"""The link to the phone. Nothing here reaches Firebase or a microphone."""

import json

import tempfile
import unittest
from pathlib import Path
from unittest import mock

import requests

from voice import assistant, phone_link as pl
from voice.speaker_check import Verdict

CASES = json.loads(
    (pl.Path(__file__).parents[1] / "shared" / "link_cases.json")
    .read_text(encoding="utf-8")
)


class RouteTest(unittest.TestCase):
    def test_which_device(self):
        for command, expected in {
            "open WhatsApp on my phone": ("phone", "open WhatsApp"),
            "On my phone, open WhatsApp.": ("phone", "open WhatsApp"),
            "turn on the torch on my mobile": ("phone", "turn on the torch"),
            "jarvis stop on my phone": ("phone", "jarvis stop"),
            "search my phone for holiday": ("phone", "search my phone for holiday"),
            "what is my phone's battery": ("phone", "what is my battery"),
            "is my phone charging": ("phone", "is my phone charging"),
            "how much battery does my phone have": (
                "phone", "how much battery does my phone have"),
            "find my resume on my phone": ("phone", "search my phone for my resume"),
            "on my phone search for Asha": ("phone", "search my phone for Asha"),
            "search the web for cats on my phone": ("phone", "search the web for cats"),
            "search Infosys in Groww on my phone": ("phone", "search Infosys in Groww"),
            "open notepad on my laptop": ("laptop", "open notepad"),
            "open notepad": ("laptop", "open notepad"),
            "what is my phone number": ("laptop", "what is my phone number"),
            "which game on my phone is best for kids": (
                "laptop", "which game on my phone is best for kids"),
            "search for a new phone": ("laptop", "search for a new phone"),
        }.items():
            with self.subTest(command):
                self.assertEqual(pl.route(command), expected)


class EnvelopeTest(unittest.TestCase):
    keys = pl.Keys(bytes.fromhex(CASES["secret"]))

    def test_the_phone_and_the_laptop_agree(self):
        self.assertEqual(self.keys.box, CASES["box"])
        for name, key in (
            ("to_phone", self.keys.to_phone), ("to_laptop", self.keys.to_laptop),
        ):
            case = CASES[name]
            self.assertEqual(pl.unseal(key, case["sealed"]), case["message"])

    def test_nothing_else_opens(self):
        sealed = pl.seal(self.keys.to_phone, {"words": "secret words"})
        self.assertNotIn("secret", sealed)
        self.assertIsNone(pl.unseal(self.keys.to_laptop, sealed))
        changed = ("A" if sealed[20] != "A" else "B").join((sealed[:20], sealed[21:]))
        self.assertIsNone(pl.unseal(self.keys.to_phone, changed))
        for junk in ("", "x", "????", None):
            self.assertIsNone(pl.unseal(self.keys.to_phone, junk))


class FakePhone:
    """Stands in for Firebase and answers with the parts it was given."""

    def __init__(self, keys, *parts):
        self.keys = keys
        self.parts = list(parts)
        self.got = []
        self.token = "phone"
        self.boxes = {}
        self.deleted = []

    def push(self, token, text):
        if token != self.token:
            return False
        self.got.append(pl.unseal(self.keys.to_phone, text))
        return True

    def read(self, path):
        if path.endswith("/address"):
            return self.boxes
        command = path.split("/")[1]
        return {
            f"r{n}": pl.seal(
                self.keys.to_laptop, {"command": command, "part": n, **part})
            for n, part in enumerate(self.parts, 1)
        }

    def delete(self, path):
        self.deleted.append(path)

    @property
    def kinds(self):
        return [message["type"] for message in self.got]


class PhoneLinkTest(unittest.TestCase):
    def setUp(self):
        self.said = []
        self.heard = []
        for name, value in (("POLL", 0), ("FIRST_ANSWER", 0.05), ("NEXT_ANSWER", 0.05)):
            patch = mock.patch.object(pl, name, value)
            patch.start()
            self.addCleanup(patch.stop)
        patch = mock.patch("builtins.print")
        patch.start()
        self.addCleanup(patch.stop)

    def run_with(self, *parts, words="send an sms", phone=None):
        saved = {"secret": pl._encode(bytes(range(32))), "token": "phone"}
        keys = pl.Keys(bytes(range(32)))
        self.phone = phone or FakePhone(keys, *parts)
        self.link = pl.PhoneLink(saved, self.phone)
        self.link.run(words, self.said.append, lambda: self.heard.pop(0))
        return self.phone

    def test_a_command_and_its_reply(self):
        phone = self.run_with(
            {"type": "got"}, {"type": "say", "text": "One."},
            {"type": "reply", "text": "Two."})
        self.assertEqual(self.said, ["One.", "Two."])
        self.assertEqual(phone.kinds, ["command"])
        self.assertEqual(phone.got[0]["words"], "send an sms")
        self.assertEqual(len(phone.deleted), 1)

    def test_a_yes_goes_to_the_phone_with_how_sure_it_is(self):
        self.heard = [None, ("yes, send", True)]
        phone = self.run_with(
            {"type": "confirm", "text": "Send it?"}, {"type": "reply", "text": "Sent."})
        self.assertEqual(phone.kinds, ["command", "read", "answer"])
        self.assertEqual(
            (phone.got[-1]["words"], phone.got[-1]["sure"]), ("yes, send", True))
        times = [message["time"] for message in phone.got]
        self.assertEqual(times, sorted(set(times)))

    def test_a_plain_yes_is_told_what_to_say(self):
        self.heard = [("yes", True), ("yes, send", True)]
        phone = self.run_with(
            {"type": "confirm", "text": "Send it?"},
            {"type": "again", "text": "Say yes, send."},
            {"type": "reply", "text": "Sent."})
        self.assertEqual(self.said, ["Send it?", "Say yes, send.", "Sent."])
        self.assertEqual(phone.got[-1]["words"], "yes, send")

    def test_an_unsure_yes_is_asked_again_and_never_made_sure(self):
        self.heard = [("yes, send", False), ("yes, send", False)]
        phone = self.run_with(
            {"type": "confirm", "text": "Send it?"},
            {"type": "tap", "text": "Tap Confirm."}, {"type": "reply", "text": "Sent."})
        self.assertIn("sure it is you", self.said[1])
        self.assertIs(phone.got[-1]["sure"], False)

    def test_a_missing_detail(self):
        self.heard = [("Ravi", True), None]
        phone = self.run_with(
            {"type": "ask", "text": "Who to?"}, {"type": "ask", "text": "What?"},
            {"type": "reply", "text": "Okay."})
        self.assertEqual([m["words"] for m in phone.got[1:]], ["Ravi", ""])

    def test_silence_and_strange_answers(self):
        self.run_with()
        self.assertIn("did not answer", self.said[-1])
        self.assertEqual(self.phone.kinds, ["command", "end"])
        self.run_with({"type": "got"})
        self.assertIn("stopped answering", self.said[-1])
        self.run_with({"type": "reply", "text": "Do this", "part": 7})
        self.assertIn("not from your phone", self.said[-1])
        self.run_with(words="x" * 5000)
        self.assertIn("too long", self.said[-1])
        self.assertEqual(self.phone.got, [])

    def test_no_internet(self):
        phone = mock.Mock()
        phone.push.side_effect = requests.ConnectionError
        self.run_with(phone=phone)
        self.assertIn("could not reach", self.said[-1])

    def test_a_new_address_is_found(self):
        keys = pl.Keys(bytes(range(32)))
        phone = FakePhone(keys, {"type": "reply", "text": "Hi."})
        phone.token = "new"
        phone.boxes = {
            "r1": pl.seal(keys.to_laptop, {"token": "older", "time": 1}),
            "r2": pl.seal(keys.to_laptop, {"token": "new", "time": 2}),
            "r3": "junk",
        }
        with mock.patch.object(pl, "save_link") as save:
            self.run_with(phone=phone)
        self.assertEqual(self.said, ["Hi."])
        self.assertEqual(save.call_args[0][0]["token"], "new")

    def test_the_link_is_saved_encrypted(self):
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "private" / "link.bin"
            with mock.patch.object(pl, "LINK_FILE", file), \
                    mock.patch.object(pl, "Firebase"):
                self.assertIsNone(pl.load_link())
                pl.save_link({
                    "secret": pl._encode(bytes(32)), "token": "address",
                    "account": {}, "database": "https://x",
                })
                self.assertNotIn(b"address", file.read_bytes())
                self.assertIsNotNone(pl.load_link())
                file.write_bytes(b"damaged")
                with self.assertRaises(pl.PhoneLinkError):
                    pl.load_link()

    def test_settings_come_from_the_right_app(self):
        def client(package):
            return {
                "client_info": {
                    "mobilesdk_app_id": package,
                    "android_client_info": {"package_name": package}},
                "api_key": [{"current_key": "k"}],
            }
        services = {
            "project_info": {"project_id": "p", "project_number": "1"},
            "client": [client("other"), client(pl.PHONE_APP)],
        }
        self.assertEqual(pl.app_settings(services)["app"], pl.PHONE_APP)
        services["client"].pop()
        with self.assertRaises(SystemExit):
            pl.app_settings(services)


class AssistantTest(unittest.TestCase):
    def setUp(self):
        self.said = []
        self.phone = mock.Mock()
        self.check = mock.Mock()
        for name, value in (
            ("PHONE", self.phone), ("VOICE_CHECK", self.check),
            ("speak", self.said.append), ("LAST_WAS_FOR_PHONE", False),
            ("handle_local_command", mock.Mock(return_value="local")),
        ):
            patch = mock.patch.object(assistant, name, value)
            patch.start()
            self.addCleanup(patch.stop)

    def test_only_commands_for_the_phone_go_there(self):
        self.assertTrue(assistant.process_command("open WhatsApp on my phone"))
        self.assertEqual(self.phone.run.call_args[0][0], "open WhatsApp")
        assistant.handle_local_command.assert_not_called()
        assistant.process_command("open notepad on my laptop")
        assistant.handle_local_command.assert_called_with("open notepad")
        self.assertEqual(self.phone.run.call_count, 1)

    def test_a_follow_up_goes_to_the_same_device(self):
        assistant.process_command("price of Tata Motors on Groww on my phone")
        self.assertEqual(self.phone.run.call_args[0][0], "price of Tata Motors on Groww")
        assistant.process_command("and Infosys")
        self.assertEqual(self.phone.run.call_args[0][0], "and Infosys")
        assistant.process_command("and open notepad on my laptop")
        assistant.process_command("what about Paint")
        self.assertEqual(self.phone.run.call_count, 2)
        assistant.process_command("open WhatsApp on my phone")
        assistant.process_command("open notepad")
        self.assertEqual(self.phone.run.call_count, 3)

    def test_nothing_is_sent_without_a_link_or_a_known_voice(self):
        for name in ("PHONE", "VOICE_CHECK"):
            with mock.patch.object(assistant, name, None):
                assistant.process_command("open WhatsApp on my phone")
        self.phone.run.assert_not_called()
        self.assertEqual(len(self.said), 2)

    def test_the_stricter_check_decides_whether_it_was_surely_the_user(self):
        with mock.patch.object(assistant, "hear", lambda: ("yes", (0.5, 1))):
            for verdict, sure in ((Verdict.MATCH, True), (Verdict.UNSURE, False)):
                self.check.judge.return_value = verdict
                self.assertEqual(assistant.hear_for_phone(), ("yes", sure))
            self.check.judge.assert_called_with((0.5, 1), strict=True)


if __name__ == "__main__":
    unittest.main()
