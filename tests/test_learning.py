"""What the laptop learns, with an in-memory database."""

import os
import unittest
from datetime import datetime, timedelta, timezone
from unittest import mock

# Nothing here may reach the real database.
os.environ["MONGODB_URI"] = "mongodb://127.0.0.1:1"

from fastapi import FastAPI
from fastapi.testclient import TestClient

from backend import learning
from voice import learning as voice_learning


class Found(list):
    def sort(self, key, direction):
        return Found(sorted(self, key=lambda one: one[key], reverse=direction < 0))

    def limit(self, count):
        return Found(self[:count])


class FakeEpisodes:
    """The few MongoDB operations that backend/learning.py uses."""

    TESTS = {
        "$gte": lambda a, b: a >= b,
        "$lt": lambda a, b: a < b,
        "$ne": lambda a, b: a != b,
    }

    def __init__(self):
        self.items = []

    def _fits(self, item, query):
        for key, wanted in query.items():
            if key not in item:
                return False
            tests = wanted if isinstance(wanted, dict) else None
            if tests is None and item[key] != wanted:
                return False
            if tests and not all(
                self.TESTS[name](item[key], value) for name, value in tests.items()
            ):
                return False
        return True

    def find(self, query, fields=None):
        return Found(one for one in self.items if self._fits(one, query))

    def find_one(self, query, sort):
        return next(iter(self.find(query).sort(*sort[0])), None)

    def insert_one(self, item):
        self.items.append({"_id": len(self.items), **item})

    def update_one(self, query, change):
        next(iter(self.find(query))).update(change["$set"])

    def delete_many(self, query):
        gone = self.find(query)
        self.items = [one for one in self.items if one not in gone]
        return mock.Mock(deleted_count=len(gone))


class LearningTest(unittest.TestCase):
    def setUp(self):
        self.episodes = FakeEpisodes()
        for patch in (
            mock.patch.object(learning, "episodes_collection", self.episodes),
            mock.patch.dict(os.environ, {"JARVIS_LEARNING": "on"}),
        ):
            patch.start()
            self.addCleanup(patch.stop)
        app = FastAPI()
        app.include_router(learning.router)
        self.client = TestClient(app)

    def say(self, words, place="chat", ok=True, ms=100):
        answer = self.client.post(
            "/episodes",
            json={"words": words, "place": place, "ok": ok, "ms": ms},
        )
        self.assertEqual(answer.status_code, 200, answer.text)
        return self.episodes.items[-1] if self.episodes.items else None

    def test_messages_and_secrets_are_not_kept(self):
        for words in (
            "message Asha I am late", "tell Asha the train is here",
            "my otp is 482913", "the code is 4829", "my password is rosebud",
            "send 9876543210 a hello", "my number is 98765 43210",
        ):
            self.assertEqual(self.say(words)["words"], "", words)
        for words in ("tell me a joke", "open notepad", "what is 12 times 40"):
            self.assertEqual(self.say(words)["words"], words)

    def test_a_correction_helps_with_the_next_similar_command(self):
        self.say("explain the merge sort")
        self.assertEqual(learning.corrections_like("explain merge sort"), "")
        self.say("no, I meant the quick sort")
        self.assertEqual(self.episodes.items[0]["outcome"], "corrected")
        self.assertEqual(
            learning.corrections_like("explain merge sort please"),
            '- By "explain the merge sort" the user meant "the quick sort".')
        self.assertEqual(learning.corrections_like("open notepad"), "")

    def test_an_old_command_is_not_corrected(self):
        self.say("explain the merge sort")["time"] -= timedelta(minutes=11)
        self.say("no, I meant the quick sort")
        self.assertEqual(self.episodes.items[0]["outcome"], "success")

    def test_it_forgets_after_90_days_or_when_told(self):
        self.say("open notepad")["time"] -= timedelta(days=91)
        self.say("open paint")
        self.assertEqual([one["words"] for one in self.episodes.items], ["open paint"])
        self.assertEqual(self.client.delete("/episodes").json()["deleted"], 1)
        self.assertEqual(self.episodes.items, [])

    def test_it_can_be_turned_off(self):
        with mock.patch.dict(os.environ, {"JARVIS_LEARNING": "off"}):
            self.assertIsNone(self.say("open notepad"))

    def test_the_week_in_numbers(self):
        self.say("open notepad", "laptop")["time"] = (
            datetime.now(timezone.utc) - timedelta(days=8))
        for ms in range(100, 2100, 100):
            self.say("open paint", "laptop", ok=ms > 100, ms=ms)
        week = self.client.get("/learning/summary").json()
        self.assertEqual(week["commands"], 20)
        self.assertEqual(week["places"]["laptop"], {
            "commands": 20, "outcomes": {"failed": 1, "success": 19},
            "p50_ms": 1000, "p95_ms": 1900})
        self.assertNotIn("paint", str(week))

    def test_the_laptop_understands_the_same_corrections(self):
        self.assertEqual(
            voice_learning.CORRECTION.pattern, learning.CORRECTION.pattern)
        self.assertEqual(voice_learning.meant("No, I meant open paint."), "open paint")
        self.assertEqual(voice_learning.meant("I meant to say open paint"), "open paint")
        for words in ("I said hello", "no", "what do you mean", "open paint"):
            self.assertIsNone(voice_learning.meant(words), words)


if __name__ == "__main__":
    unittest.main()
