-- The same option called again on the same day (owner, 30 Dec 2026): a second try after the first one closed points
-- to the first call, so the channel's score counts the option once.
ALTER TABLE trade_call ADD COLUMN repeat_of uuid REFERENCES trade_call (id);
