-- Call details for later study (28 Dec 2026), for every call including watch-only. NULL means unknown, never guessed.
-- The index columns are information only; an index level is never used as an option price.
ALTER TABLE trade_call ADD COLUMN posted_at timestamp with time zone;
ALTER TABLE trade_call ADD COLUMN bought_at timestamp with time zone;
ALTER TABLE trade_call ADD COLUMN days_to_expiry integer;
ALTER TABLE trade_call ADD COLUMN risk_to_sl numeric(14, 2);
ALTER TABLE trade_call ADD COLUMN reward_to_t1 numeric(14, 2);
ALTER TABLE trade_call ADD COLUMN minutes_to_entry numeric(10, 2);
ALTER TABLE trade_call ADD COLUMN high_after_buy numeric(12, 2);
ALTER TABLE trade_call ADD COLUMN low_after_buy numeric(12, 2);
ALTER TABLE trade_call ADD COLUMN index_at_call numeric(12, 2);
ALTER TABLE trade_call ADD COLUMN index_move_15m numeric(12, 2);
