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

    public void onPost(ChannelPost post) {
        String text = post.text();
        Result result = parser.parse(text);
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
            Plan.log("channel post", text, "Update from the channel (" + u.claim().summary() + "). Saved as its claim"
                    + (call == null ? " without a call (not clear which)" : " for its call") + ". Never traded.");
            log.save(new PostLog.Entry(post, "UPDATE", null, u.claim().summary(), "SAVED AS CLAIM",
                    call == null ? "not clear which call it is about" : "never traded", null, call, u.claim()));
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
