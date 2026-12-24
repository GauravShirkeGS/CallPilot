CREATE TABLE trade_call (
    id           uuid PRIMARY KEY,
    trade_date   date           NOT NULL,
    symbol       varchar(20)    NOT NULL,
    entry        numeric(12, 2) NOT NULL,
    stop_loss    numeric(12, 2) NOT NULL,
    target       numeric(12, 2) NOT NULL,
    exit_rule    varchar(20)    NOT NULL,
    trail        numeric(12, 2) NOT NULL,
    reason       text,
    raw_message  text           NOT NULL,
    risk_budget  numeric(14, 2) NOT NULL,
    status       varchar(20)    NOT NULL,
    note         text,
    last_price   numeric(12, 2),
    created_at   timestamptz    NOT NULL
);
CREATE INDEX idx_trade_call_date ON trade_call (trade_date);

-- One main position per call, plus one comparison position per exit rule.
CREATE TABLE position (
    id            uuid PRIMARY KEY,
    call_id       uuid           NOT NULL REFERENCES trade_call (id) ON DELETE CASCADE,
    is_main       boolean        NOT NULL,
    exit_rule     varchar(20)    NOT NULL,
    quantity      integer        NOT NULL CHECK (quantity > 0),
    open_quantity integer        NOT NULL CHECK (open_quantity BETWEEN 0 AND quantity),
    buy_price     numeric(12, 2) NOT NULL,
    initial_stop  numeric(12, 2) NOT NULL,
    stop          numeric(12, 2) NOT NULL,
    target        numeric(12, 2) NOT NULL,
    trail         numeric(12, 2) NOT NULL,
    high          numeric(12, 2) NOT NULL,
    half_booked   boolean        NOT NULL,
    gross         numeric(14, 2) NOT NULL,
    charges       numeric(14, 2) NOT NULL,
    exit_reason   varchar(40),
    closed_at     timestamptz
);
CREATE INDEX idx_position_call ON position (call_id);
CREATE INDEX idx_position_open ON position (call_id) WHERE open_quantity > 0;

-- update_id is Telegram's own number, so a message can never be processed twice.
CREATE TABLE telegram_message (
    update_id     bigint PRIMARY KEY,
    sender_id     bigint      NOT NULL,
    body          text        NOT NULL,
    sent_at       timestamptz NOT NULL,
    received_at   timestamptz NOT NULL,
    processing_ms numeric(10, 1),
    reply         text
);

CREATE TABLE app_state (
    id      smallint PRIMARY KEY CHECK (id = 1),
    stopped boolean NOT NULL
);
INSERT INTO app_state (id, stopped) VALUES (1, false);
