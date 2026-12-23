"""The link to the phone. Nothing here reaches Firebase or a microphone."""

import json

import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import numpy as np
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
            "open WhatsApp on my phone and message rasgulla saying hello": (
                "phone", "open WhatsApp and message rasgulla saying hello"),
            "message Ravi on WhatsApp on my phone saying I am late": (
                "phone", "message Ravi on WhatsApp saying I am late"),
            "message Ravi saying I left it on my phone and went home": (
                None, "message Ravi saying I left it on my phone and went home"),
            "open notepad on laptop": ("laptop", "open notepad"),
            "open WhatsApp on phone": ("phone", "open WhatsApp"),
            "message Ravi I am on phone": (None, "message Ravi I am on phone"),
            "message Ravi I am on laptop": (None, "message Ravi I am on laptop"),
            "open notepad": (None, "open notepad"),
            "what is my phone number": (None, "what is my phone number"),
            "which game on my phone is best for kids": (
                None, "which game on my phone is best for kids"),
            "search for a new phone": (None, "search for a new phone"),
        }.items():
            with self.subTest(command):
                self.assertEqual(pl.route(command), expected)

    def test_what_only_a_phone_can_do(self):
        for command in (
            "call Ras Gullu", "message rasgulla saying hello", "send an SMS to mom",
            "I want you to turn on the torch", "please read my notifications",
            "open WhatsApp and message Ravi", "WhatsApp Ravi saying where are you",
        ):
            self.assertTrue(pl.only_phone(command), command)
        for command in (
            "open notepad", "what is a message queue", "text file ideas",
            "call me sir", "tell me a joke", "search for WhatsApp web",
        ):
            self.assertFalse(pl.only_phone(command), command)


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

    def run_with(self, *parts, words="send an sms", phone=None, **more):
        saved = {"secret": pl._encode(bytes(range(32))), "token": "phone"}
        keys = pl.Keys(bytes(range(32)))
        self.phone = phone or FakePhone(keys, *parts)
        self.link = pl.PhoneLink(saved, self.phone)
        self.is_done = self.link.run(
            words, self.said.append, lambda: self.heard.pop(0), **more)
        if self.link._cleaning:
            self.link._cleaning.join()
        return self.phone

    def test_a_command_and_its_reply(self):
        phone = self.run_with(
            {"type": "got"}, {"type": "say", "text": "One."},
            {"type": "reply", "text": "Two."})
        self.assertEqual(self.said, ["One.", "Two."])
        self.assertEqual(phone.kinds, ["command"])
        self.assertEqual(phone.got[0]["words"], "send an sms")
        self.assertEqual(len(phone.deleted), 1)

    def test_the_laptop_knows_that_the_phone_scrolls_on(self):
        self.run_with({"type": "reply", "text": "Scrolling.", "scrolling": True})
        self.assertTrue(self.link.is_scrolling)
        self.phone.parts = [{"type": "reply", "text": "Stopped.", "scrolling": False}]
        self.link.run("stop scrolling", self.said.append, lambda: None)
        self.assertFalse(self.link.is_scrolling)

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
        self.heard = [("Ravi", True), None, None]
        phone = self.run_with(
            {"type": "ask", "text": "Who to?"}, {"type": "ask", "text": "What?"},
            {"type": "reply", "text": "Okay."})
        self.assertEqual([m["words"] for m in phone.got[1:]], ["Ravi", ""])

    def test_an_answer_that_was_not_heard_well_gets_a_second_try(self):
        self.heard = [None, ("Ravi", True)]
        phone = self.run_with(
            {"type": "ask", "text": "Who to?"}, {"type": "reply", "text": "Okay."})
        self.assertEqual(phone.got[-1]["words"], "Ravi")

    def test_a_closed_connection_is_opened_again(self):
        firebase = pl.Firebase.__new__(pl.Firebase)
        firebase._session = mock.Mock()
        firebase._database = "https://x"
        good = mock.Mock(json=lambda: {"r1": "a"})
        firebase._session.request.side_effect = [requests.ConnectionError, good]
        self.assertEqual(firebase.read("box"), {"r1": "a"})
        firebase._session.request.side_effect = requests.ConnectionError
        with self.assertRaises(requests.ConnectionError):
            firebase.read("box")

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

    def test_a_lost_answer_does_not_end_the_command(self):
        phone = FakePhone(
            pl.Keys(bytes(range(32))), {"type": "reply", "text": "Sent."})
        answers = [requests.ReadTimeout, requests.ConnectionError]
        read = phone.read
        phone.read = mock.Mock(side_effect=lambda path: read(path) if not answers
                               else (_ for _ in ()).throw(answers.pop()))
        phone.delete = mock.Mock(side_effect=requests.ReadTimeout)
        self.run_with(phone=phone)
        self.assertEqual(self.said, ["Sent."])
        self.assertEqual(phone.kinds, ["command"])
        self.assertTrue(self.is_done)

        phone.read = mock.Mock(side_effect=requests.ReadTimeout)
        self.run_with(phone=phone)
        self.assertIn("could not reach", self.said[-1])
        self.assertFalse(self.is_done)

    def test_the_user_can_cut_in(self):
        parts = ({"type": "say", "text": "One moment."},
                 {"type": "confirm", "text": "Send it?"},
                 {"type": "reply", "text": "Sent."})
        # While it speaks, and while the phone works.
        for more in ({}, {"is_interrupted": lambda: True}):
            phone = FakePhone(pl.Keys(bytes(range(32))), *parts)
            link = pl.PhoneLink({"secret": pl._encode(bytes(range(32))),
                                 "token": "phone"}, phone)
            with self.assertRaises(pl.Interrupted):
                link.run("send it", lambda text: True, self.fail, **more)
            # Nothing goes on there.
            self.assertEqual(phone.kinds, ["command", "end"])

    def test_a_question_that_needs_a_yes_is_not_cut_short(self):
        asked = []
        self.heard = [("yes, send", True)]
        self.run_with(
            {"type": "confirm", "text": "Send it?"},
            {"type": "reply", "text": "Sent."}, ask=asked.append)
        self.assertEqual((asked, self.said), (["Send it?"], ["Sent."]))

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


class SpeechTest(unittest.TestCase):
    def test_prices_are_spoken(self):
        self.assertEqual(
            assistant.as_spoken("*Infosys* is ₹1,106.00, TCS Rs. 3,010.50."),
            "Infosys is 1,106 rupees, TCS 3,010.50 rupees.")
        with mock.patch.object(assistant.subprocess, "run") as run, \
                mock.patch("builtins.print"):
            assistant.speak_whole("₹407.65 €5 नमस्ते")
        run.call_args.kwargs["input"].encode(run.call_args.kwargs["encoding"])


class AssistantTest(unittest.TestCase):
    def setUp(self):
        self.said = []
        self.phone = mock.Mock(is_scrolling=False)
        self.check = mock.Mock()
        for name, value in (
            ("PHONE", self.phone), ("VOICE_CHECK", self.check),
            ("speak", self.speak), ("TALKING_TO_PHONE", False),
            ("CUT_IN", False), ("UNANSWERED", None), ("LAST_SAID", ""),
            ("new_name_score", lambda: lambda frame: 0.0),
            ("handle_local_command", mock.Mock(return_value="local")),
        ):
            patch = mock.patch.object(assistant, name, value)
            patch.start()
            self.addCleanup(patch.stop)
        # Nothing here may reach a backend that is running.
        patch = mock.patch.object(assistant.learning, "record")
        self.recorded = patch.start()
        self.addCleanup(patch.stop)

    def speak(self, text, may_interrupt=True):
        self.said.append(text)
        self.whole = not may_interrupt

    def sent(self):
        return [call.args[0] for call in self.phone.run.call_args_list]

    def test_stop_ends_scrolling_and_not_jarvis(self):
        for words in ("stop", "okay stop it", "Hey Jarvis stop", "pause", "enough",
                      "stop scrolling the reels"):
            self.phone.run.reset_mock()
            self.phone.is_scrolling = True
            self.assertTrue(assistant.process_command(words), words)
            self.assertEqual(self.sent(), ["stop scrolling"], words)
            # Said twice, because the first one took a moment.
            self.phone.is_scrolling = False
            self.assertTrue(assistant.process_command("stop"), words)
            self.assertEqual(len(self.sent()), 1, words)
        self.assertFalse(assistant.process_command("stop"))

    def test_the_name_or_perhaps_the_user_ends_scrolling(self):
        self.phone.is_scrolling = True
        with mock.patch.object(assistant.speaking, "NameWatch"):
            with mock.patch.object(
                assistant, "record", side_effect=assistant.speaking.Interrupted
            ):
                self.assertEqual(assistant.listen(), "stop scrolling")
            with mock.patch.object(assistant, "record", return_value=[1]):
                self.check.judge.return_value = Verdict.UNSURE
                self.assertEqual(assistant.listen(), "stop scrolling")
                # The voices in the videos.
                self.check.judge.return_value = Verdict.OTHER
                self.check.score.return_value = (0.1, 1.0)
                self.assertIsNone(assistant.listen())
        self.assertEqual(self.said, [])

    def test_stop_after_a_cut_does_not_close_jarvis(self):
        for words in ("stop", "wait", "okay stop it", "Jarvis stop", "be quiet please"):
            assistant.CUT_IN = True
            self.assertTrue(assistant.process_command(words), words)
        self.assertEqual(self.said, [])
        self.assertFalse(assistant.process_command("stop"))

    def test_what_was_said_can_be_heard_again(self):
        assistant.LAST_SAID = "It is 352 rupees."
        assistant.process_command("what did you say")
        assistant.CUT_IN = True
        assistant.process_command("go on")
        self.assertEqual(self.said, ["It is 352 rupees."] * 2)

    def test_a_command_without_an_answer_is_tried_again(self):
        self.phone.run.return_value = False
        sent = self.say(
            "message rasgulla on WhatsApp saying testing Jarvis",
            "proceed with the last command I gave you",
            "it is online check it again")
        self.assertEqual(
            sent, [("message rasgulla on WhatsApp saying testing Jarvis", False)] * 3)
        # Something new is not taken for it, and an answer settles it.
        self.phone.run.return_value = True
        self.assertEqual(self.say("call Ravi again", "try again"),
                         [("call Ravi again", True), ("try again", True)])

        assistant.TALKING_TO_PHONE = False
        assistant.handle_local_command.return_value = None
        with mock.patch.object(assistant, "wait_for", lambda work: work()), \
                mock.patch.object(assistant, "ask_jarvis") as ask:
            ask.return_value = ("No connection.", False)
            assistant.process_command("tell me a joke")
            assistant.process_command("try again")
        self.assertEqual([call.args for call in ask.call_args_list],
                         [("tell me a joke",)] * 2)

    def test_how_a_command_went_is_recorded(self):
        def last():
            return self.recorded.call_args.args[:3]

        assistant.process_command("open notepad")
        self.assertEqual(last(), ("laptop", "open notepad", True))
        assistant.handle_local_command.return_value = "I couldn't find a file named a."
        assistant.process_command("open file a")
        self.assertEqual(last(), ("laptop", "open file a", False))
        self.phone.run.return_value = False
        assistant.process_command("open WhatsApp on my phone")
        self.assertEqual((last()[0], last()[2]), ("phone", False))

    def test_a_correction_runs_what_was_meant(self):
        assistant.process_command("no, I meant open notepad")
        assistant.handle_local_command.assert_called_with("open notepad")
        # It cannot stand for a yes to an open question about a file.
        with mock.patch.object(
            assistant.system_control, "PENDING_ACTION", {"type": "delete"}
        ):
            assistant.process_command("no, I meant yes")
        assistant.handle_local_command.assert_called_with("no, I meant yes")

    def test_a_question_about_a_file_is_heard_to_its_end(self):
        with mock.patch.object(
            assistant.system_control, "PENDING_ACTION", {"type": "delete"}
        ):
            assistant.process_command("delete file notes.txt")
        self.assertTrue(self.whole)

    def test_the_conversation_goes_on_after_a_restart(self):
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(
            assistant, "SESSION_FILE", Path(folder) / "private" / "conversation.txt"
        ), mock.patch.object(assistant, "CURRENT_SESSION_ID", ""):
            assistant.load_session()
            first = assistant.CURRENT_SESSION_ID
            assistant.CURRENT_SESSION_ID = ""
            assistant.load_session()
            self.assertEqual(assistant.CURRENT_SESSION_ID, first)
            assistant.process_command("start a new conversation")
            self.assertNotEqual(assistant.CURRENT_SESSION_ID, first)

    def test_its_name_stops_work_that_takes_too_long(self):
        with mock.patch.object(assistant.speaking, "NameWatch") as watch:
            watch.return_value.heard.return_value = True
            with self.assertRaises(assistant.speaking.Interrupted):
                assistant.wait_for(lambda: time.sleep(0.2))
            watch.return_value.close.assert_called()
            watch.return_value.heard.return_value = False
            self.assertEqual(assistant.wait_for(lambda: 5), 5)

    def test_only_commands_for_the_phone_go_there(self):
        self.assertTrue(assistant.process_command("open WhatsApp on my phone"))
        self.assertEqual(self.phone.run.call_args[0][0], "open WhatsApp")
        assistant.handle_local_command.assert_not_called()
        assistant.process_command("open notepad on my laptop")
        assistant.handle_local_command.assert_called_with("open notepad")
        self.assertEqual(self.phone.run.call_count, 1)

    def say(self, *commands):
        """What the phone got: the words, and whether they go on from the last."""

        self.phone.run.reset_mock()
        for command in commands:
            assistant.process_command(command)
        return [
            (call.args[0], call.kwargs["follow_up"])
            for call in self.phone.run.call_args_list
        ]

    def test_the_conversation_stays_with_the_phone(self):
        self.assertEqual(self.say(
            "check it again and message rasgulla on WhatsApp on my phone",
            "hello I am testing Jarvis I am Jarvis", "Tata Motors",
            "what is the price of Infosys", "open calculator",
        ), [
            ("check it again and message rasgulla on WhatsApp", False),
            ("hello I am testing Jarvis I am Jarvis", True), ("Tata Motors", True),
            ("what is the price of Infosys", True), ("open calculator", True),
        ])
        assistant.handle_local_command.assert_not_called()

    def test_the_laptop_gets_what_is_only_for_it(self):
        for command in ("open notepad", "open my downloads folder",
                        "delete file notes.txt", "what time is it on my laptop"):
            self.assertEqual(
                self.say("open WhatsApp on my phone", command, "tell me a joke"),
                [("open WhatsApp", False)], command)
        # A yes to deleting a file here is not for the phone.
        self.say("open WhatsApp on my phone")
        with mock.patch.object(
            assistant.system_control, "PENDING_ACTION", {"type": "delete"}
        ):
            self.assertEqual(self.say("yes"), [])

    def test_what_only_the_phone_can_do_needs_no_device_name(self):
        self.assertEqual(self.say("call Ras Gullu"), [("call Ras Gullu", False)])
        with mock.patch.object(assistant, "PHONE", None):
            assistant.TALKING_TO_PHONE = False
            self.assertEqual(self.say("call Ras Gullu"), [])

    def test_sleep_ends_the_talk_with_the_phone(self):
        for words in ("sleep", "I want you to sleep", "pause Jarvis",
                      "Jarvis, please go to sleep now."):
            self.assertTrue(assistant.is_sleep_command(words), words)
        for words in ("pause", "pause the music", "I want to sleep early", ""):
            self.assertFalse(assistant.is_sleep_command(words), words)
        assistant.TALKING_TO_PHONE = True
        with mock.patch.object(assistant, "listen", lambda: "sleep"):
            assistant.continuous_conversation()
        self.assertFalse(assistant.TALKING_TO_PHONE)

    def test_switching_back_to_the_laptop(self):
        for words in ("switch back to laptop", "switch to the laptop",
                      "search to laptop", "Jarvis, come back to my laptop now",
                      "I want you to go back to the computer", "leave my phone",
                      "back on laptop", "Hey Jarvis", "Jarvis"):
            self.assertEqual(self.say("open WhatsApp on my phone", words),
                             [("open WhatsApp", False)], words)
            self.assertFalse(assistant.TALKING_TO_PHONE, words)
            self.assertIn("laptop", self.said[-1])
        self.say("open WhatsApp on my phone", "switch to laptop and open notepad")
        assistant.handle_local_command.assert_called_with("open notepad")
        for words in ("switch on my laptop", "search laptop prices",
                      "go back to the last page", "use my phone"):
            self.assertIsNone(assistant.BACK_TO_LAPTOP.fullmatch(words), words)

    def test_closing_jarvis_works_while_talking_to_the_phone(self):
        for words in ("shutdown Jarvis", "shut down", "exit Jarvis",
                      "shutdown Jarvis yourself on laptop", "turn yourself off",
                      "I want you to search to laptop and turn yourself off",
                      "Jarvis, shut yourself down please", "close Jarvis"):
            assistant.TALKING_TO_PHONE = True
            self.assertIs(assistant.process_command(words), False, words)
        for words in ("s l e e p", "sleep on laptop", "go back to sleep",
                      "switch to laptop and go to sleep"):
            assistant.TALKING_TO_PHONE = True
            self.assertEqual(
                assistant.process_command(words), assistant.STANDBY, words)
            self.assertFalse(assistant.TALKING_TO_PHONE)
        self.phone.run.assert_not_called()
        # These are for the devices, and the phone's own stop stays there.
        for words in ("shut down my laptop", "turn off the torch",
                      "Jarvis stop on my phone", "close Instagram"):
            assistant.TALKING_TO_PHONE = True
            self.assertIs(assistant.process_command(words), True, words)

    def test_its_name_is_heard_in_any_voice(self):
        self.check.score.return_value = (0.5, 1.0)
        with mock.patch.object(assistant, "record", return_value=[1]), \
                mock.patch.object(assistant, "recognizer") as google:
            for verdict in (Verdict.UNSURE, Verdict.OTHER):
                self.check.judge.return_value = verdict
                self.assertIsNone(assistant.listen())
                with mock.patch.object(
                    assistant, "new_name_score", lambda: lambda frame: 1.0
                ):
                    self.assertEqual(assistant.listen(), assistant.ITS_NAME)
            google.recognize_google.assert_not_called()

    def test_a_question_of_the_phone_can_be_left(self):
        self.check.judge.return_value = Verdict.MATCH
        self.addCleanup(setattr, assistant, "SAID_INSTEAD", None)
        with mock.patch.object(
            assistant, "hear", lambda: ("go to sleep", (0.9, 1))
        ):
            with self.assertRaises(assistant.speaking.Interrupted):
                assistant.hear_for_phone()
        # It goes to standby without listening again.
        with mock.patch.object(assistant, "listen", self.fail):
            self.assertTrue(assistant.continuous_conversation())

    def test_thanks_need_no_language_model(self):
        self.assertEqual(self.say("open WhatsApp on my phone", "thank you Jarvis"),
                         [("open WhatsApp", False)])
        self.assertTrue(assistant.TALKING_TO_PHONE)

    def test_only_one_jarvis_runs(self):
        with mock.patch.object(assistant, "ONLY_COPY", None):
            first = assistant.is_only_copy()
            self.assertFalse(assistant.is_only_copy())
            if first:
                assistant.ctypes.windll.kernel32.CloseHandle(
                    assistant.ctypes.c_void_p(assistant.ONLY_COPY))

    def record(self, *levels, early=None):
        """Records from a microphone that hears these levels, 0.1 s each."""

        frames = [np.full((1600, 1), level, dtype=np.int16) for level in levels]
        stream = mock.MagicMock()
        stream.__enter__.return_value.read.side_effect = (
            lambda count: (frames.pop(0), False))
        with mock.patch.object(assistant.sd, "InputStream", return_value=stream), \
                mock.patch.object(assistant, "ROOM_NOISE", None):
            return assistant.record(early=early)

    def test_words_said_at_once_are_not_lost(self):
        spoken = [2000] * 6
        quiet = [50] * 90
        # Before, this was taken for a loud room.
        heard = self.record(50, 60, *spoken, *quiet)
        self.assertEqual(int((heard == 2000).sum()) // 1600, 6)
        self.assertIsNone(self.record(*[600] * 5, *[700] * 90))

    def test_words_are_worked_out_during_the_silence(self):
        spoken, seconds = [2000] * 6, lambda sound: len(sound) / 16000

        def hears(command, *levels):
            """How long it recorded, and how often it asked for the words."""
            understand = mock.Mock(return_value=((0.9, 1), Verdict.MATCH, command))
            early = assistant.EarlyHearing(understand)

            class Now:
                def __init__(self, target, daemon):
                    self.start = target
            with mock.patch.object(assistant.threading, "Thread", Now):
                sound = self.record(*levels, early=early)
            self.assertEqual(early.result(sound)[2], command)
            return round(seconds(sound), 1), understand.call_count

        start = [50] * 5
        # 0.5 s before the words, which may be the start of them, then 0.6 s.
        whole, count = hears("open notepad", *start, *spoken, *[50] * 90)
        self.assertEqual(count, 1)
        # An unfinished sentence gets the full time.
        longer, _ = hears("remind me to", *start, *spoken, *[50] * 90)
        self.assertEqual(round(longer - whole, 1), 0.3)
        # After a pause, only everything together counts.
        _, count = hears("open notepad and paint", *start, *spoken, *[50] * 5,
                         *spoken, *[50] * 90)
        self.assertEqual(count, 2)

    def test_slow_recognition_never_makes_the_wait_longer_than_before(self):
        early = assistant.EarlyHearing(lambda audio: None)
        with mock.patch.object(assistant.threading, "Thread"):
            sound = self.record(*[50] * 5, *[2000] * 6, *[50] * 90, early=early)
        quiet = int((sound[-1600 * 14:] == 50).sum()) // 1600
        self.assertEqual(quiet, 11)

    def test_other_voices_never_reach_google(self):
        self.check.score.return_value = (0.1, 1)
        with mock.patch.object(assistant.recognizer, "recognize_google") as google:
            for verdict in (Verdict.OTHER, Verdict.UNSURE):
                self.check.judge.return_value = verdict
                self.assertEqual(
                    assistant.understand(np.zeros(1600, np.int16))[1:], (verdict, None))
            google.assert_not_called()
            self.check.judge.return_value = Verdict.MATCH
            google.return_value = "open notepad "
            self.assertEqual(
                assistant.understand(np.zeros(1600, np.int16))[2], "open notepad")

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
