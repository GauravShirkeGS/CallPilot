package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Saves what was understood and decided for every channel post, and finds the call an update is about. */
public interface PostLog {
    ZoneId IST = ZoneId.of("Asia/Kolkata");

    /**
     * kind: CALL (read as a call; the decision says what was done), UPDATE (a claim, never traded), REFUSED (looks like
     * a call but is not clear), IGNORED or EDIT.
     */
    record Entry(ChannelPost post, String kind, Tag tag, String understood, String decision, String reason,
                 UUID callId, Long linkedEvent, Claim claim) {}

    void save(Entry entry);

    /** The event id of the call post (CALL or REFUSED) with this Telegram message id in this channel. */
    Optional<Long> callEvent(long channelId, long messageId);

    /**
     * Event ids of call posts (CALL or REFUSED) in this channel posted from from up to and including upTo, oldest
     * first. Inclusive, because Telegram times are in whole seconds and an update can come in the same second.
     */
    List<Long> callEvents(long channelId, Instant from, Instant upTo);

    /** Sets the final decision of a post saved earlier (a split call's header, once it is joined or refused). */
    default void finish(long eventId, String kind, Tag tag, String understood, String decision, String reason, UUID callId) {}

    /** The call that a call post (by its event id) created, if it created one. */
    /** The first saved post with this message id: its event, the call it started (if any), its kind and decision. */
    record Original(long eventId, UUID callId, String kind, String decision) {}

    /** The original of a deleted post, or empty when it was never saved or read. */
    default Optional<Original> original(long channelId, long messageId) {
        return Optional.empty();
    }

    /** Marks a saved post as deleted by the channel at this time. Nothing is ever removed. */
    default void markDeleted(long eventId, Instant at) {}

    default Optional<UUID> callOf(long eventId) {
        return Optional.empty();
    }

    /**
     * The call an update is about: the post it replies to, if that is a call; without a reply, the only call posted in
     * the same channel earlier that day. Null when unclear: then the claim is saved without a call.
     */
    static Long link(ChannelPost update, PostLog log) {
        if (update.replyTo() != null) {
            return log.callEvent(update.channelId(), update.replyTo()).orElse(null);
        }
        if (update.postedAt() == null) {
            return null;
        }
        LocalDate day = LocalDate.ofInstant(update.postedAt(), IST);
        List<Long> calls = log.callEvents(update.channelId(), day.atStartOfDay(IST).toInstant(), update.postedAt());
        return calls.size() == 1 ? calls.get(0) : null;
    }

    PostLog NONE = new PostLog() {
        public void save(Entry entry) {}
        public Optional<Long> callEvent(long channelId, long messageId) { return Optional.empty(); }
        public List<Long> callEvents(long channelId, Instant from, Instant upTo) { return List.of(); }
    };

    /** "SENSEX 82700 PE, nearest expiry · buy 160 ++ · SL 100 · targets 180 / 200 · RISKY". */
    static String describe(Command.Buy b) {
        StringBuilder s = new StringBuilder();
        Command.OptionSpec o = b.option();
        s.append(o == null ? "stock " + b.symbol()
                : o.label() + ", " + (o.hasExpiry() ? "expiry " + o.expiryText() : "nearest expiry"));
        s.append(" · buy ").append(plain(b.entry()));
        if (b.entryHigh() != null) {
            s.append(" to ").append(plain(b.entryHigh()));
        } else if (b.above()) {
            s.append(" ++ (at or above)");
        }
        s.append(" · SL ").append(plain(b.stopLoss())).append(" · target").append(b.targets().size() > 1 ? "s " : " ")
                .append(String.join(" / ", b.targets().stream().map(PostLog::plain).toList()));
        if (b.tag() != Tag.NORMAL) {
            s.append(" · ").append(b.tag());
        }
        return s.toString();
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
