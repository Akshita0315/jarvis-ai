"""POST /chat with a stand-in for NVIDIA and no database."""

import os
import threading
import unittest
from types import SimpleNamespace as Is
from unittest import mock

# Nothing here may reach the real database or a real account.
os.environ["MONGODB_URI"] = "mongodb://127.0.0.1:1"
os.environ["NVIDIA_API_KEY"] = "test"

from fastapi import FastAPI
from fastapi.testclient import TestClient

from backend import chat


class ChatTest(unittest.TestCase):
    def setUp(self):
        self.asked = []
        self.saved = mock.Mock()
        together = threading.Barrier(3, timeout=5)

        def reads(value):
            # Fails unless all three run at the same time.
            return lambda *_: together.wait() * 0 or value

        def create(**request):
            self.asked.append(request["messages"])
            reply = Is(message=Is(content=" Paris. "))
            return Is(choices=[reply])

        for name, value in (
            ("get_conversation_history", lambda *_: reads([])()),
            ("get_memories", lambda *_: reads(["The user likes tea"])()),
            ("corrections_like", lambda *_: reads("")()),
            ("save_conversation", self.saved),
            ("client", Is(chat=Is(completions=Is(create=create)))),
        ):
            patch = mock.patch.object(chat, name, value)
            patch.start()
            self.addCleanup(patch.stop)
        app = FastAPI()
        app.include_router(chat.router)
        self.client = TestClient(app)

    def ask(self, **more):
        answer = self.client.post(
            "/chat", json={"message": "capital of France", "session_id": "s", **more})
        self.assertEqual(answer.status_code, 200, answer.text)
        self.assertEqual(answer.json()["jarvis_response"], "Paris.")
        return self.asked[-1][0]["content"]

    def test_a_reply_is_given_and_then_saved(self):
        system = self.ask()
        self.assertIn("likes tea", system)
        self.assertNotIn("read aloud", system)
        self.saved.assert_called_once_with("s", "capital of France", "Paris.")

    def test_a_reply_that_is_read_aloud_is_short(self):
        self.assertIn("one to three short sentences", self.ask(spoken=True))

    def test_an_answer_is_not_lost_when_it_cannot_be_saved(self):
        self.saved.side_effect = OSError
        with mock.patch("traceback.print_exc"), mock.patch("builtins.print"):
            self.ask()


if __name__ == "__main__":
    unittest.main()
