"""Tests for the reader's heartbeat. No Telegram, no database: fakes only.  Run: python -m unittest test_reader"""
import asyncio
import sys
import types
import unittest

# Without psycopg or Telethon installed, stand-ins are enough: these tests use neither.
for name in ("psycopg", "telethon"):
    try:
        __import__(name)
    except ImportError:
        stub = types.ModuleType(name)
        stub.OperationalError = Exception
        stub.TelegramClient = object
        stub.events = types.SimpleNamespace()
        stub.functions = types.SimpleNamespace(updates=types.SimpleNamespace(GetStateRequest=lambda: "GetState"))
        sys.modules[name] = stub

import reader  # noqa: E402


class FakeDb:
    def __init__(self):
        self.calls = []

    def execute(self, sql, params=()):
        self.calls.append((sql, params))


class FakeClient:
    def __init__(self, connected=True, answers=True):
        self.connected = connected
        self.answers = answers

    def is_connected(self):
        return self.connected

    async def __call__(self, request):
        if not self.answers:
            raise ConnectionError("no answer")
        return "state"


class HeartbeatTest(unittest.TestCase):
    def test_written_only_when_telegram_answers(self):
        db = FakeDb()
        self.assertTrue(asyncio.run(reader.heartbeat_once(FakeClient(), db, -100)))
        self.assertEqual(1, len(db.calls))
        self.assertIn("reader_heartbeat", db.calls[0][0])
        self.assertEqual((-100,), db.calls[0][1])

    def test_not_written_while_disconnected(self):
        db = FakeDb()
        self.assertFalse(asyncio.run(reader.heartbeat_once(FakeClient(connected=False), db, -100)))
        self.assertEqual([], db.calls)

    def test_not_written_when_telegram_does_not_answer(self):
        db = FakeDb()
        self.assertFalse(asyncio.run(reader.heartbeat_once(FakeClient(answers=False), db, -100)))
        self.assertEqual([], db.calls)

    def test_every_thirty_seconds(self):
        self.assertEqual(30, reader.HEARTBEAT_EVERY)


if __name__ == "__main__":
    unittest.main()
