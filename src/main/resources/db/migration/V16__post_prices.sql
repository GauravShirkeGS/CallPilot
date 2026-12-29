-- Our live price at each channel post about a call (the call, ACTIVE, targets, prices, "SL hit", ...) and one minute
-- later (29 Dec 2026), to check the channel's claims. NULL: no price was available (unknown, never guessed).
CREATE TABLE post_price (
    event_id      bigint PRIMARY KEY,
    call_id       uuid NOT NULL REFERENCES trade_call (id),
    symbol        text NOT NULL,
    post          text NOT NULL,
    posted_at     timestamp with time zone NOT NULL,
    price_at_post numeric(12, 2),
    later_at      timestamp with time zone,
    price_later   numeric(12, 2)
);
CREATE INDEX post_price_call ON post_price (call_id, posted_at);
