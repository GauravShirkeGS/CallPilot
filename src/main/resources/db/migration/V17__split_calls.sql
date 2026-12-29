-- Calls split over several posts (29 Dec 2026): the target and stop loss posts are saved as PART, linked to the header.
ALTER TABLE channel_post_result DROP CONSTRAINT channel_post_result_kind_check;
ALTER TABLE channel_post_result ADD CONSTRAINT channel_post_result_kind_check
    CHECK (kind IN ('CALL', 'UPDATE', 'REFUSED', 'IGNORED', 'EDIT', 'PART'));

-- "SL UPDATE 80": recorded on the call, never followed. The replay shows what following it would have done.
ALTER TABLE trade_call ADD COLUMN sl_update_to numeric(12, 2);
ALTER TABLE trade_call ADD COLUMN sl_update_at timestamp with time zone;
