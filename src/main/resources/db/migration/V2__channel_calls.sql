-- Same definition as in reader/reader.py, which may have created the table already.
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

-- Start after everything recorded so far, so old posts are never traded.
ALTER TABLE app_state ADD COLUMN last_channel_event_id bigint NOT NULL DEFAULT 0;
UPDATE app_state SET last_channel_event_id = (SELECT coalesce(max(id), 0) FROM channel_post_event);

-- True for "BUY X ABOVE 150": never fill below the entry.
ALTER TABLE trade_call ADD COLUMN entry_above boolean NOT NULL DEFAULT false;
