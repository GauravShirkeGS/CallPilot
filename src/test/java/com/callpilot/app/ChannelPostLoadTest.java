package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.callpilot.core.ChannelPost;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Loading a channel post from the database (30 Dec 2026): a post that is not a reply must not become a reply to
 * message 0. That bug kept the 09:19 SENSEX 82400 CALL split call from being joined with its target and stop loss.
 */
class ChannelPostLoadTest {
    /** A one-row ResultSet that answers wasNull() for the last column read, as JDBC does. */
    private static ResultSet row(Map<String, Object> values) {
        Object[] last = {null};
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLong" -> {
                        last[0] = values.get((String) args[0]);
                        yield last[0] == null ? 0L : ((Number) last[0]).longValue();
                    }
                    case "getString", "getTimestamp" -> {
                        last[0] = values.get((String) args[0]);
                        yield last[0];
                    }
                    case "wasNull" -> last[0] == null;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Map<String, Object> post(Long replyTo) {
        Map<String, Object> v = new HashMap<>();
        v.put("id", 1920L);
        v.put("channel_id", -100L);
        v.put("message_id", 12321L);
        v.put("reply_to_id", replyTo);
        v.put("kind", "NEW");
        v.put("body", "TGT 490/530/570++");
        v.put("posted_at", Timestamp.from(Instant.parse("2026-12-30T03:49:08Z")));
        return v;
    }

    @Test
    void aPostThatIsNotAReplyHasNoReply() throws Exception {
        ChannelPost p = JdbcStore.post(row(post(null)));
        assertNull(p.replyTo());
        assertEquals(12321L, p.messageId());
        assertEquals(Instant.parse("2026-12-30T03:49:08Z"), p.postedAt());
    }

    @Test
    void aReplyKeepsTheMessageItRepliesTo() throws Exception {
        assertEquals(12320L, JdbcStore.post(row(post(12320L))).replyTo());
    }
}
