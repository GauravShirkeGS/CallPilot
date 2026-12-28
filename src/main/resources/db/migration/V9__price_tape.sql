-- The live price sequence of every bought call (account and watch-only), from the buy until square-off, so new exit
-- rules can be replayed fairly later. Repeated identical prices are skipped. Written in batches in the background.
CREATE TABLE price_tick (
    id      bigserial PRIMARY KEY,
    call_id uuid NOT NULL REFERENCES trade_call (id),
    symbol  varchar(40) NOT NULL,
    price   numeric(12, 2) NOT NULL,
    at      timestamp with time zone NOT NULL
);
CREATE INDEX price_tick_call_at ON price_tick (call_id, at);
