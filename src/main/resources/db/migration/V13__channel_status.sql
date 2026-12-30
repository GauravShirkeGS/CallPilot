-- "Active", "Wait for active" and "Not active" are three different updates (29 Dec 2026). Before this, "Not active"
-- was saved as "active"; the saved posts are corrected here so they show what the channel really said.
ALTER TABLE trade_call ADD COLUMN active_at timestamp with time zone;
ALTER TABLE trade_call ADD COLUMN wait_at timestamp with time zone;
ALTER TABLE trade_call ADD COLUMN not_active_at timestamp with time zone;

UPDATE channel_post_result r
SET understood = regexp_replace(r.understood, '(^|, )active(,|$)', '\1not active\2'),
    claim_summary = regexp_replace(coalesce(r.claim_summary, ''), '(^|, )active(,|$)', '\1not active\2')
FROM channel_post_event e
WHERE e.id = r.event_id AND r.kind = 'UPDATE' AND upper(e.body) ~ '(NOT|NO|NT)\s+(YET\s+)?ACTIV';
