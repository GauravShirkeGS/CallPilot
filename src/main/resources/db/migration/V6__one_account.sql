-- One virtual account (SMALL). Calls it does not take (BTST, stocks, calls skipped by a limit) are followed as
-- WATCH ONLY with 1 lot: never part of the account, its limits or its results.
ALTER TABLE trade_call
    ADD COLUMN watch_only   boolean NOT NULL DEFAULT false,
    ADD COLUMN watch_reason text;
CREATE INDEX idx_trade_call_account ON trade_call (trade_date) WHERE NOT watch_only;

-- New trades stop when the account total falls to the floor, until RESUME. Survives a restart.
ALTER TABLE app_state ADD COLUMN paused boolean NOT NULL DEFAULT false;
