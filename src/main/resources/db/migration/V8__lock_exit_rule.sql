-- Exit rule LOCK (28 Dec 2026), compared in the background next to T1, STEP and PROTECT: target 1 moves the stop to
-- target 1, halfway to the next target and that target move it up again, the last target sells all.
ALTER TABLE trade_call DROP CONSTRAINT trade_call_exit_rule_check;
ALTER TABLE trade_call ADD CONSTRAINT trade_call_exit_rule_check CHECK (exit_rule IN ('T1', 'STEP', 'PROTECT', 'LOCK'));
ALTER TABLE position DROP CONSTRAINT position_exit_rule_check;
ALTER TABLE position ADD CONSTRAINT position_exit_rule_check CHECK (exit_rule IN ('T1', 'STEP', 'PROTECT', 'LOCK'));
