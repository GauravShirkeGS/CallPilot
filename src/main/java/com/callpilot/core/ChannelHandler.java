package com.callpilot.core;

import com.callpilot.core.ChannelPostParser.Result;
import java.time.Instant;

/**
 * Acts on channel posts. Calls are sent to the engine and you are told on Telegram what was done and why. Updates
 * ("Active", "144", "First tg done", "Sl hit", ...) are never traded and send no alert: they are saved as the channel's
 * claimed result, linked to their call. Every post is saved with what was understood, the decision and the reason.
 */
public class ChannelHandler {
    private final ChannelPostParser parser = new ChannelPostParser();
    private final TradingEngine engine;
    private final Notifier notifier;
    private final PostLog log;

    public ChannelHandler(TradingEngine engine, Notifier notifier) {
        this(engine, notifier, PostLog.NONE);
    }

    public ChannelHandler(TradingEngine engine, Notifier notifier, PostLog log) {
        this.engine = engine;
        this.notifier = notifier;
        this.log = log;
    }

    /** For tests and old callers: a post without channel details. */
    public void onPost(String kind, String text, Instant postedAt) {
        onPost(new ChannelPost(0, 0, 0, null, kind, text, postedAt));
    }

    /** A split call waits this long after its header for the target and stop loss; the freshness check counts from it too. */
    public static final java.time.Duration SPLIT_WAIT = java.time.Duration.ofSeconds(60);

    /** A split call's header and the parts that came so far. Never bought until the stop loss and targets are known. */
    private static final class Pending {
        final ChannelPost header;
        final SplitCall.Header h;
        java.util.List<java.math.BigDecimal> targets;
        java.math.BigDecimal stop;
        final java.util.List<String> texts = new java.util.ArrayList<>();
        final java.util.Set<Long> messages = new java.util.HashSet<>();

        Pending(ChannelPost header, SplitCall.Header h) {
            this.header = header;
            this.h = h;
            messages.add(header.messageId());
        }
    }

    private Pending pending;

    /** Gives up a split call whose parts did not all come within SPLIT_WAIT of its header. */
    public synchronized void expire(Instant now) {
        if (pending != null && pending.header.postedAt() != null && now.isAfter(pending.header.postedAt().plus(SPLIT_WAIT))) {
            refusePending("the target and stop loss did not both come within " + SPLIT_WAIT.toSeconds() + " seconds");
        }
    }

    public synchronized void onPost(ChannelPost post) {
        if (post.postedAt() != null) {
            expire(post.postedAt());
        }
        if (split(post)) {
            return;
        }
        String text = post.text();
        Result result = parser.parse(text);
        if (pending != null && !(result instanceof Result.Ignored)) {
            refusePending(result instanceof Result.Update
                    ? "an update came before its target and stop loss were both known, so it is not clear"
                    : "another call came before its target and stop loss were both known");
        }
        if (post.kind().equals("EDIT")) {
            // Edits never change a trade: the price has moved on and the change may be a correction of any kind.
            Plan.log("edited channel post", text, "Edited posts never change a trade. You will only be told about it.");
            if (!(result instanceof Result.Ignored)) {
                notifier.send("The channel edited a post. Nothing was changed.\n\n" + text, null);
            }
            log.save(new PostLog.Entry(post, "EDIT", null, understood(result), "NOTHING",
                    "edited posts never change a trade", null, null, null));
            return;
        }
        if (result instanceof Result.Ignored) {
            Plan.log("channel post", text, "Not a call and not an update. Nothing will be done.");
            log.save(new PostLog.Entry(post, "IGNORED", null, "", "NOTHING", "not a call and not an update", null, null, null));
        } else if (result instanceof Result.Update u && u.claim().activity() != null) {
            Long[] link = {PostLog.link(post, log)};
            String done = status(post, u.claim().activity(), link);
            Plan.log("channel post", text, "Status update from the channel (" + u.claim().summary() + "): " + done + ".");
            log.save(new PostLog.Entry(post, "UPDATE", null, u.claim().summary(), "STATUS UPDATE", done, null, link[0],
                    u.claim()));
            notePost(post, link[0], u.claim().summary());
        } else if (result instanceof Result.Update u) {
            Long call = PostLog.link(post, log);
            String reason = call == null ? "not clear which call it is about" : "never traded";
            if (call != null && u.claim().slUpdate() != null) {
                java.util.Optional<java.util.UUID> id = log.callOf(call);
                reason = id.isPresent() ? engine.noteSlUpdate(id.get(), u.claim().slUpdate(), post.postedAt())
                        : "SL UPDATE saved; its call was never followed";
            }
            Plan.log("channel post", text, "Update from the channel (" + u.claim().summary() + "). Saved as its claim"
                    + (call == null ? " without a call (not clear which)" : " for its call") + ". Never traded.");
            log.save(new PostLog.Entry(post, "UPDATE", null, u.claim().summary(), "SAVED AS CLAIM", reason, null, call,
                    u.claim()));
            notePost(post, call, u.claim().summary());
        } else if (result instanceof Result.Refused r) {
            Plan.log("channel post", text, "Looks like a call but is not clear enough: " + r.why() + ". Nothing will be done.");
            notifier.send("Channel post not traded: " + r.why() + ".\n\n" + text, null);
            log.save(new PostLog.Entry(post, "REFUSED", null, r.understood(), "REFUSED", r.why(), null, null, null));
        } else if (result instanceof Result.Call c) {
            Command.Buy buy = c.buy();
            Plan.log("channel post", text, engine.plan(buy, post.postedAt()));
            String understood = PostLog.describe(buy);
            try {
                TradingEngine.Accepted a = engine.accept(buy, text, post.postedAt());
                notifier.send("Channel call " + buy.symbol() + ": " + a.message(), null);
                log.save(new PostLog.Entry(post, "CALL", buy.tag(), understood, a.watchOnly() ? "WATCH ONLY" : "ACCEPTED",
                        a.message(), a.callId(), null, null));
                engine.notePost(post.eventId(), a.callId(), "call", post.postedAt());
            } catch (CallPilotException e) {
                notifier.send("Channel post not used: " + e.getMessage() + "\n\n" + text, null);
                log.save(new PostLog.Entry(post, "CALL", buy.tag(), understood, "REFUSED", e.getMessage(), null, null, null));
            }
        }
    }

    /**
     * Finds the call an ACTIVE, WAIT or NOT_ACTIVE update is about and acts on it. A reply means the call it replies
     * to. Without a reply: the latest waiting or open call, but only if no newer call post came after it (for example
     * a refused one, which the update could be about). When unclear, nothing is done and the reason is returned.
     * link[0] is set to the call post's event when one was found.
     */
    private String status(ChannelPost post, Claim.Activity what, Long[] link) {
        java.util.UUID target;
        if (post.replyTo() != null) {
            if (link[0] == null) {
                return "unclear which call: it replies to a post that is not a call. Nothing done";
            }
            java.util.Optional<java.util.UUID> id = log.callOf(link[0]);
            if (id.isEmpty() || !engine.isWaitingOrOpen(id.get())) {
                return "the call it replies to is not waiting or open. Nothing done";
            }
            target = id.get();
        } else {
            java.util.Optional<java.util.UUID> live = engine.latestLiveCall();
            if (live.isEmpty() || post.postedAt() == null) {
                return "unclear which call: no call is waiting or open. Nothing done";
            }
            java.time.LocalDate day = java.time.LocalDate.ofInstant(post.postedAt(), PostLog.IST);
            java.util.List<Long> events = log.callEvents(post.channelId(), day.atStartOfDay(PostLog.IST).toInstant(),
                    post.postedAt());
            Long last = events.isEmpty() ? null : events.get(events.size() - 1);
            if (last == null || !live.equals(log.callOf(last))) {
                return "unclear which call: a newer call post came after the latest waiting or open call. Nothing done";
            }
            target = live.get();
            link[0] = last;
        }
        return engine.onChannelStatus(target, what, post.postedAt());
    }

    /**
     * Handles the posts of a split call: its header, and its target and stop loss parts while it waits. An edit of
     * one of its posts refuses it. Returns true when the post was used here.
     */
    private boolean split(ChannelPost post) {
        if (post.kind().equals("EDIT")) {
            if (pending != null && pending.messages.contains(post.messageId())) {
                refusePending("one of its posts was edited");
            }
            return false;
        }
        SplitCall.Header h = SplitCall.header(post.text());
        if (h != null) {
            if (pending != null) {
                refusePending("another call came before its target and stop loss were both known");
            }
            pending = new Pending(post, h);
            pending.texts.add(h.rest());
            String understood = h.underlying() + " " + h.strike().toPlainString() + " " + h.type() + " (split call) · buy above "
                    + h.from().toPlainString() + (h.to() == null ? "" : "-" + h.to());
            Plan.log("channel post", post.text(), "A split call: waiting up to " + SPLIT_WAIT.toSeconds()
                    + " seconds for its target and stop loss. Nothing is bought before the stop loss is known.");
            log.save(new PostLog.Entry(post, "CALL", Tag.of(post.text()), understood, "WAITING FOR PARTS",
                    "waiting for the target and stop loss posts (" + SPLIT_WAIT.toSeconds() + " seconds)", null, null, null));
            return true;
        }
        SplitCall.Part part = SplitCall.part(post.text());
        if (part == null || pending == null || post.channelId() != pending.header.channelId()
                || (post.replyTo() != null && post.replyTo() != pending.header.messageId())) {
            return false;
        }
        long header = pending.header.eventId();
        String what;
        if (part instanceof SplitCall.Part.Targets t) {
            if (pending.targets != null) {
                log.save(new PostLog.Entry(post, "PART", null, "targets", "PART OF CALL", "a second target post", null, header, null));
                refusePending("two target posts");
                return true;
            }
            pending.targets = t.targets();
            what = "targets " + String.join(" / ", t.targets().stream().map(java.math.BigDecimal::toPlainString).toList());
        } else {
            SplitCall.Part.Stop s = (SplitCall.Part.Stop) part;
            if (pending.stop != null) {
                log.save(new PostLog.Entry(post, "PART", null, "stop loss", "PART OF CALL", "a second stop loss post", null, header, null));
                refusePending("two stop loss posts");
                return true;
            }
            pending.stop = s.stop();
            what = "stop loss " + s.stop().toPlainString();
        }
        pending.texts.add(part.rest());
        pending.messages.add(post.messageId());
        log.save(new PostLog.Entry(post, "PART", null, what, "PART OF CALL", "part of the split call above", null, header, null));
        if (pending.targets != null && pending.stop != null) {
            joinPending();
        }
        return true;
    }

    private void joinPending() {
        Pending p = pending;
        pending = null;
        ChannelPost header = p.header;
        String joined = header.text() + "\n(targets " + p.targets + ", stop loss " + p.stop.toPlainString() + ")";
        Command.Buy buy;
        try {
            buy = SplitCall.join(p.h, p.targets, p.stop, p.texts);
        } catch (CallPilotException e) {
            finishRefused(p, e.getMessage());
            return;
        }
        String understood = PostLog.describe(buy) + " (joined from " + p.messages.size() + " posts)";
        Plan.log("channel split call", joined, engine.plan(buy, header.postedAt()));
        try {
            // The freshness check counts from the header's time.
            TradingEngine.Accepted a = engine.accept(buy, joined, header.postedAt());
            notifier.send("Channel call " + buy.symbol() + " (joined from " + p.messages.size() + " posts): " + a.message(), null);
            log.finish(header.eventId(), "CALL", buy.tag(), understood, a.watchOnly() ? "WATCH ONLY" : "ACCEPTED", a.message(),
                    a.callId());
            engine.notePost(header.eventId(), a.callId(), "call", header.postedAt());
        } catch (CallPilotException e) {
            notifier.send("Channel post not used: " + e.getMessage() + "\n\n" + joined, null);
            log.finish(header.eventId(), "CALL", buy.tag(), understood, "REFUSED", e.getMessage(), null);
        }
    }

    private void refusePending(String why) {
        Pending p = pending;
        pending = null;
        if (p != null) {
            finishRefused(p, why);
        }
    }

    private void finishRefused(Pending p, String why) {
        Plan.log("channel split call", p.header.text(), "Not traded: " + why + ".");
        notifier.send("Channel split call not traded: " + why + ".\n\n" + p.header.text(), null);
        log.finish(p.header.eventId(), "REFUSED", Tag.of(p.header.text()), p.h.underlying() + " " + p.h.strike().toPlainString()
                + " " + p.h.type() + " (split call)", "REFUSED", "split call: " + why, null);
    }

    /** Our price at an update about a call (by its call post's event), and one minute later. */
    private void notePost(ChannelPost post, Long callEvent, String what) {
        if (callEvent != null) {
            log.callOf(callEvent).ifPresent(id -> engine.notePost(post.eventId(), id, what, post.postedAt()));
        }
    }

    private static String understood(Result result) {
        if (result instanceof Result.Call c) {
            return PostLog.describe(c.buy());
        }
        if (result instanceof Result.Update u) {
            return u.claim().summary();
        }
        return result instanceof Result.Refused r ? r.understood() : "";
    }
}
