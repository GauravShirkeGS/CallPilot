-- Live prices (Angel One). Paper trading only.

-- A trade closed without a valid price (for example an expired option that got no live price) is marked here
-- and left out of the results.
ALTER TABLE trade_call ADD COLUMN unreliable boolean NOT NULL DEFAULT false;

-- With live prices a stock trade keeps its NSE token, so it can be subscribed again after a restart.
ALTER TABLE trade_call ADD CONSTRAINT trade_call_stock_exchange CHECK (
    instrument = 'OPT' OR exchange IS NULL OR (exchange = 'NSE' AND token IS NOT NULL));
