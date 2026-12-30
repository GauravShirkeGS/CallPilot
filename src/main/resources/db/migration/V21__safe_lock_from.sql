-- Owner, 30 Dec 2026: the replay is approved. From 31 Dec 2026 the account's exit rule is SAFE_LOCK; calls bought
-- before keep their rule, and T1 keeps running in the background on every call.
UPDATE app_state SET safe_lock_from = DATE '2026-12-31' WHERE id = 1;
