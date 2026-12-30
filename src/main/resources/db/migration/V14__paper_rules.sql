-- New paper account rules from 30 Dec 2026 (owner, 29 Dec 2026): no daily loss limit and no 3-a-day limit, risk 3,000
-- a trade, the most lots that fit the purse and that risk, and the floor of 10,500 only a warning. The date is saved
-- so results before and after the change are shown apart.
ALTER TABLE app_state ADD COLUMN rules_from date;
UPDATE app_state SET rules_from = DATE '2026-12-30' WHERE id = 1;

-- The account's planned quantity, and the lowered highest buy price when 1 lot did not fit at the top of the entry.
ALTER TABLE trade_call ADD COLUMN plan_qty integer;
ALTER TABLE trade_call ADD COLUMN max_buy numeric(12,2);
