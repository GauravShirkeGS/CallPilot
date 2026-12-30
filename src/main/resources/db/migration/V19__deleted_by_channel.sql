-- Posts the channel deletes (owner, 30 Dec 2026). Nothing is ever removed: the post's result and its call are marked
-- with the time, and the delete itself is saved as a DELETE result.
ALTER TABLE trade_call ADD COLUMN deleted_at timestamptz;
ALTER TABLE channel_post_result ADD COLUMN deleted_at timestamptz;
ALTER TABLE channel_post_result DROP CONSTRAINT channel_post_result_kind_check;
ALTER TABLE channel_post_result ADD CONSTRAINT channel_post_result_kind_check
    CHECK (kind IN ('CALL', 'UPDATE', 'REFUSED', 'IGNORED', 'EDIT', 'PART', 'DELETE'));

-- Deletes already recorded by the reader before this change: mark their posts and calls (time = when it was seen).
UPDATE channel_post_result r SET deleted_at = d.first_seen
FROM (SELECT channel_id, message_id, min(recorded_at) AS first_seen FROM channel_post_event
      WHERE kind = 'DELETE' GROUP BY channel_id, message_id) d
JOIN channel_post_event e ON e.channel_id = d.channel_id AND e.message_id = d.message_id AND e.kind IN ('NEW', 'HISTORY')
WHERE r.event_id = e.id AND r.deleted_at IS NULL;

UPDATE trade_call c SET deleted_at = r.deleted_at
FROM channel_post_result r
WHERE r.call_id = c.id AND r.kind = 'CALL' AND r.decision <> 'REPEAT, NOT TRADED' AND r.deleted_at IS NOT NULL
  AND c.deleted_at IS NULL;
