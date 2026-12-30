-- Background tests (29 Dec 2026), 1 lot each on every followed call: own stops 1x and 1.5x the distance to target 1,
-- PROTECT_THIRD, and the entry tests ENTRY_ACTIVE and ENTRY_CROSS. Never the account's rule.
ALTER TABLE position DROP CONSTRAINT position_exit_rule_check;
ALTER TABLE position ADD CONSTRAINT position_exit_rule_check
    CHECK (exit_rule IN ('T1', 'STEP', 'PROTECT', 'LOCK', 'OWN_SL_1', 'OWN_SL_1_5', 'PROTECT_THIRD', 'ENTRY_ACTIVE', 'ENTRY_CROSS'));

-- ENTRY_CROSS: a price below the entry was seen after the post.
ALTER TABLE trade_call ADD COLUMN cross_below boolean NOT NULL DEFAULT false;
