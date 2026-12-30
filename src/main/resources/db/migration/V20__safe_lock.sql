-- SAFE_LOCK exit rule (owner, 30 Dec 2026). It runs as a background comparison on every followed call. The account
-- switches to it only from app_state.safe_lock_from, which stays empty until the owner approves the replay.
ALTER TABLE position DROP CONSTRAINT position_exit_rule_check;
ALTER TABLE position ADD CONSTRAINT position_exit_rule_check
    CHECK (exit_rule IN ('T1', 'STEP', 'PROTECT', 'LOCK', 'OWN_SL_1', 'OWN_SL_1_5', 'PROTECT_THIRD', 'SAFE_LOCK',
                         'ENTRY_ACTIVE', 'ENTRY_CROSS'));
ALTER TABLE trade_call DROP CONSTRAINT trade_call_exit_rule_check;
ALTER TABLE trade_call ADD CONSTRAINT trade_call_exit_rule_check
    CHECK (exit_rule IN ('T1', 'STEP', 'PROTECT', 'LOCK', 'SAFE_LOCK'));
ALTER TABLE app_state ADD COLUMN safe_lock_from date;
