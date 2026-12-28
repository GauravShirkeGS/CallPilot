-- Health (28 Dec 2026). reader.py writes a heartbeat every 30 seconds while it is connected to Telegram; the app
-- records when it was last alive (to mark trades UNRELIABLE after it was off) and the day it sent "CallPilot is ready".
CREATE TABLE IF NOT EXISTS reader_heartbeat (
    id         smallint PRIMARY KEY CHECK (id = 1),
    beat_at    timestamp with time zone NOT NULL,
    channel_id bigint
);
ALTER TABLE app_state ADD COLUMN alive_at timestamp with time zone;
ALTER TABLE app_state ADD COLUMN ready_day date;
