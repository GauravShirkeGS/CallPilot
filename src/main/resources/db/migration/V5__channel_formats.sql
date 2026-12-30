-- The channel's formats: entry ranges, every target, RISKY/BTST tags, and what was decided for every post.

-- "170 - 180": buy only from entry to entry_high. targets holds every target, lowest first ("180/200").
ALTER TABLE trade_call
    ADD COLUMN entry_high numeric(12, 2),
    ADD COLUMN targets    varchar(200),
    ADD COLUMN tag        varchar(6) NOT NULL DEFAULT 'NORMAL' CHECK (tag IN ('NORMAL', 'RISKY', 'BTST'));
ALTER TABLE trade_call ADD CONSTRAINT trade_call_entry_range CHECK (entry_high IS NULL OR entry_high > entry);

-- One row per channel post: what was understood, the decision and the reason. Updates ("Active", "First tg done",
-- "110 to 140", "Sl hit") are saved here as the channel's claimed result, linked to their call when that is clear.
CREATE TABLE channel_post_result (
    event_id           bigint PRIMARY KEY REFERENCES channel_post_event (id),
    channel_id         bigint      NOT NULL,
    message_id         bigint      NOT NULL,
    posted_at          timestamptz,
    kind               varchar(8)  NOT NULL CHECK (kind IN ('CALL', 'UPDATE', 'REFUSED', 'IGNORED', 'EDIT')),
    tag                varchar(6)  CHECK (tag IN ('NORMAL', 'RISKY', 'BTST')),
    understood         text        NOT NULL DEFAULT '',
    decision           varchar(20) NOT NULL,
    reason             text        NOT NULL DEFAULT '',
    call_id            uuid REFERENCES trade_call (id),
    linked_event_id    bigint REFERENCES channel_post_event (id),
    claim_summary      text,
    claim_price        numeric(12, 2),
    claim_from         numeric(12, 2),
    claim_to           numeric(12, 2),
    claim_targets_done smallint,
    claim_all_targets  boolean,
    claim_sl_hit       boolean,
    claim_sl_update    numeric(12, 2),
    saved_at           timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX idx_post_result_message ON channel_post_result (channel_id, message_id);
CREATE INDEX idx_post_result_posted ON channel_post_result (channel_id, posted_at);
CREATE INDEX idx_post_result_linked ON channel_post_result (linked_event_id);
