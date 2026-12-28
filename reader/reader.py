"""Records posts from one Telegram channel into CallPilot's database. It only reads and never trades.

python reader.py list      show your channels and their IDs
python reader.py           record the channel until you press Ctrl+C
python reader.py export    write the latest posts to posts.txt
python reader.py history 3000   load up to 3000 older posts once (saved as HISTORY, never traded)
"""
import asyncio
import os
import re
import sys
from pathlib import Path

import psycopg
from telethon import TelegramClient, events, functions

HERE = Path(__file__).resolve().parent
HISTORY = 300  # posts loaded at every start, which also fills gaps from when the reader was off
MAX_HISTORY = 20000  # most posts "history" may load in one run
HEARTBEAT_EVERY = 30  # seconds; CallPilot treats the reader as down after 90 seconds without one

# One row per event, so edited and deleted calls stay visible.
TABLE = """
CREATE TABLE IF NOT EXISTS channel_post_event (
    id          bigserial PRIMARY KEY,
    channel_id  bigint      NOT NULL,
    message_id  bigint      NOT NULL,
    kind        varchar(10) NOT NULL CHECK (kind IN ('NEW', 'HISTORY', 'EDIT', 'DELETE')),
    posted_at   timestamptz,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    reply_to_id bigint,
    has_media   boolean     NOT NULL DEFAULT false,
    body        text        NOT NULL DEFAULT ''
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_channel_post_first
    ON channel_post_event (channel_id, message_id) WHERE kind IN ('NEW', 'HISTORY');
CREATE TABLE IF NOT EXISTS reader_heartbeat (
    id         smallint PRIMARY KEY CHECK (id = 1),
    beat_at    timestamptz NOT NULL,
    channel_id bigint
);
"""

HEARTBEAT_SQL = """INSERT INTO reader_heartbeat (id, beat_at, channel_id) VALUES (1, clock_timestamp(), %s)
                   ON CONFLICT (id) DO UPDATE SET beat_at = EXCLUDED.beat_at, channel_id = EXCLUDED.channel_id"""


def load_settings(path=HERE / ".env"):
    if not path.exists():
        sys.exit("The .env file is missing. Copy .env.example to .env and fill it in.")
    settings = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.lstrip().startswith("#"):
            key, value = line.split("=", 1)
            settings[key.strip()] = value.strip().strip("'\"")
    return settings


def need(settings, key):
    if not settings.get(key):
        sys.exit(f"{key} is empty in .env")
    return settings[key]


def connect(settings):
    try:
        db = psycopg.connect(host=settings.get("DB_HOST") or "localhost", port=settings.get("DB_PORT") or 5432,
                             dbname=settings.get("DB_NAME") or "callpilot", user=settings.get("DB_USER") or "callpilot",
                             password=settings.get("DB_PASSWORD"), autocommit=True)
    except psycopg.OperationalError as e:
        sys.exit(f"Could not open the database. Check DB_PASSWORD in .env.\n{e}")
    db.execute(TABLE)
    return db


def save(db, channel_id, message, kind):
    """Returns True when the event was new."""
    return db.execute(
        """INSERT INTO channel_post_event (channel_id, message_id, kind, posted_at, reply_to_id, has_media, body)
           VALUES (%s, %s, %s, %s, %s, %s, %s) ON CONFLICT DO NOTHING""",
        (channel_id, message.id, kind, message.date, message.reply_to_msg_id, message.media is not None,
         message.raw_text or "")).rowcount == 1


def utf8_console():
    """Windows prints in cp1252, which has no emojis: print in UTF-8 and replace anything unprintable, also when the
    output goes to a log file, so an emoji can never stop the reader."""
    for stream in (sys.stdout, sys.stderr):
        if stream is not None and hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def show(kind, text):
    print(f"[{kind}] {(text or '(no text)').splitlines()[0][:90]}", flush=True)


async def open_client(settings):
    os.umask(0o077)  # the session file can open your Telegram account, so only you may read it
    api_id = need(settings, "TELEGRAM_API_ID")
    if not api_id.isdigit():
        sys.exit("TELEGRAM_API_ID must be a number.")
    client = TelegramClient(str(HERE / "callpilot"), int(api_id), need(settings, "TELEGRAM_API_HASH"))
    await client.start(phone=lambda: input("Phone number with country code, for example +91...: "))
    return client


async def list_channels(client):
    print("\nID               Name")
    async for d in client.iter_dialogs():
        if d.is_channel:
            print(f"{d.id:<16} {d.name}")
    print("\nPut the ID, with its minus sign, into TELEGRAM_CHANNEL_ID in .env")


async def find_channel(client, settings):
    wanted = need(settings, "TELEGRAM_CHANNEL_ID")
    async for d in client.iter_dialogs():
        if str(d.id) == wanted:
            return d
    sys.exit(f"You are not in a channel with ID {wanted}. Run: python reader.py list")


async def load_history(client, db, channel, limit):
    """Saves up to limit of the newest posts as HISTORY. Posts already saved are skipped. Returns how many were new.
    CallPilot never trades HISTORY posts: it only acts on NEW ones."""
    added = 0
    async for message in client.iter_messages(channel.entity, limit=limit):
        if message.action is None:  # skip notices such as "channel photo changed"
            added += save(db, channel.id, message, "HISTORY")
    return added


async def history(client, settings, limit):
    channel = await find_channel(client, settings)
    added = await load_history(client, connect(settings), channel, limit)
    print(f"Loaded {added} older posts from {channel.name} (checked the newest {limit}). "
          "They are saved as HISTORY and never traded.", flush=True)


async def heartbeat_once(client, db, channel_id):
    """Writes the heartbeat only when Telegram really answers right now. Returns True when written."""
    if not client.is_connected():
        return False
    try:
        await asyncio.wait_for(client(functions.updates.GetStateRequest()), timeout=10)
    except Exception:
        return False
    db.execute(HEARTBEAT_SQL, (channel_id,))
    return True


async def heartbeat(client, db, channel_id):
    """Every HEARTBEAT_EVERY seconds, while connected. A database error is shown and tried again next time."""
    while True:
        try:
            await heartbeat_once(client, db, channel_id)
        except Exception as e:
            print(f"Heartbeat not saved ({type(e).__name__}). Trying again in {HEARTBEAT_EVERY} seconds.", flush=True)
        await asyncio.sleep(HEARTBEAT_EVERY)


async def record(client, settings):
    channel = await find_channel(client, settings)
    db = connect(settings)

    @client.on(events.NewMessage(chats=channel.entity))
    async def on_new(event):
        if save(db, channel.id, event.message, "NEW"):
            show("NEW", event.raw_text)

    @client.on(events.MessageEdited(chats=channel.entity))
    async def on_edit(event):
        # Telegram also reports an edit when only reactions or view counts change.
        last = db.execute("""SELECT body FROM channel_post_event WHERE channel_id = %s AND message_id = %s
                             AND kind <> 'DELETE' ORDER BY id DESC LIMIT 1""", (channel.id, event.id)).fetchone()
        if last is None or last[0] != (event.raw_text or ""):
            save(db, channel.id, event.message, "EDIT")
            show("EDIT", event.raw_text)

    @client.on(events.MessageDeleted(chats=channel.entity))
    async def on_delete(event):
        for message_id in event.deleted_ids:
            db.execute("INSERT INTO channel_post_event (channel_id, message_id, kind) VALUES (%s, %s, 'DELETE')",
                       (channel.id, message_id))
            show("DELETE", f"post {message_id}")

    added = await load_history(client, db, channel, HISTORY)
    print(f"Loaded {added} older posts. Recording {channel.name}. Press Ctrl+C to stop.", flush=True)
    beat = asyncio.get_running_loop().create_task(heartbeat(client, db, channel.id))
    try:
        await client.run_until_disconnected()
    finally:
        beat.cancel()


def clean(text):
    text = re.sub(r"(https?://|www\.|t\.me/)\S+", "[link]", text)
    text = re.sub(r"(?<!\w)@\w+", "[name]", text)
    return re.sub(r"(?<!\d)(?:\+?91[\s-]?)?[6-9]\d{4}[\s-]?\d{5}(?!\d)", "[phone]", text)


def export(settings, path=HERE / "posts.txt"):
    rows = connect(settings).execute(
        """SELECT kind, posted_at, has_media, body FROM channel_post_event
           WHERE channel_id = %s ORDER BY coalesce(posted_at, recorded_at) DESC, id DESC LIMIT 100""",
        (int(need(settings, "TELEGRAM_CHANNEL_ID")),)).fetchall()
    blocks = [f"--- {kind} {posted.astimezone():%d %b %H:%M:%S}{' [image/file]' if media else ''}\n{clean(body)}"
              if posted else f"--- {kind}" for kind, posted, media, body in reversed(rows)]
    path.write_text("\n\n".join(blocks) + "\n", encoding="utf-8")
    print(f"Wrote {len(rows)} posts to {path}")


def history_limit(args):
    """The number after "history", 3000 when left out."""
    if not args:
        return 3000
    if len(args) > 1 or not args[0].isdigit() or not 1 <= int(args[0]) <= MAX_HISTORY:
        sys.exit(f"Use: python reader.py history 3000 (a number from 1 to {MAX_HISTORY})")
    return int(args[0])


async def main(command, limit=None):
    settings = load_settings()
    client = await open_client(settings)
    try:
        if command == "list":
            await list_channels(client)
        elif command == "history":
            await history(client, settings, limit)
        else:
            await record(client, settings)
    finally:
        await client.disconnect()


if __name__ == "__main__":
    utf8_console()
    command = sys.argv[1] if len(sys.argv) > 1 else "record"
    if command not in ("list", "record", "export", "history"):
        sys.exit(__doc__)
    limit = history_limit(sys.argv[2:]) if command == "history" else None
    try:
        export(load_settings()) if command == "export" else asyncio.run(main(command, limit))
    except KeyboardInterrupt:
        print("Stopped.")
