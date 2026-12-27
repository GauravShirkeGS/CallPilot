-- Exit rules from 27 Dec 2026: T1 (main: sell all at target 1), STEP and PROTECT (compared in the background).
-- FULL meant the same as T1. HALF_TRAIL, TRAIL and MANUAL have no new meaning; there were no trades when they were
-- retired, so the CHECK below would stop this migration rather than silently relabel one.
UPDATE trade_call SET exit_rule = 'T1' WHERE exit_rule = 'FULL';
UPDATE position SET exit_rule = 'T1' WHERE exit_rule = 'FULL';
ALTER TABLE trade_call ADD CONSTRAINT trade_call_exit_rule_check CHECK (exit_rule IN ('T1', 'STEP', 'PROTECT'));
ALTER TABLE position ADD CONSTRAINT position_exit_rule_check CHECK (exit_rule IN ('T1', 'STEP', 'PROTECT'));
