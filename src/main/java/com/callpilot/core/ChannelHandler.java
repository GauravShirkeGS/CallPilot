package com.callpilot.core;

import com.callpilot.core.ChannelPostParser.Result;
import java.time.Instant;

/**
 * Acts on channel posts. Calls are sent to the engine and you are told on Telegram what was done and why. Updates
 * ("Active", "144", "First tg done", "Sl hit", ...) are never traded and send no alert: they are saved as the channel's
 * claimed result, linked to their call. Every post is saved with what was understood, the decision and the reason.
 */
public class ChannelHandler {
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

    /** A split call waits this long after its first post for the target and stop loss; the freshness check counts from it too. */
    public static final java.time.Duration SPLIT_WAIT = ChannelReader.WAIT;

    private final ChannelReader reader = new ChannelReader();

    /** Gives up a split call whose parts did not all come within SPLIT_WAIT of its first post. */
    public synchronized void expire(Instant now) {
        act(reader.expire(now));
    }

    public synchronized void onPost(ChannelPost post) {
        act(reader.onPost(post));
    }

    private void act(java.util.List<ChannelReader.Out> outs) {
        for (ChannelReader.Out o : outs) {
            if (o instanceof ChannelReader.Out.Read r) {
                single(r.post(), r.result());
            } else if (o instanceof ChannelReader.Out.Waiting w) {
                Plan.log("channel post", w.post().text(), "A call without its " + w.missing() + ": waiting up to "
                        + SPLIT_WAIT.toSeconds() + " seconds for them. Nothing is bought before the stop loss is known.");
                log.save(new PostLog.Entry(w.post(), "CALL", Tag.of(w.post().text()), w.understood() + " (split call)",
                        "WAITING FOR PARTS", "waiting for the " + w.missing() + " (" + SPLIT_WAIT.toSeconds() + " seconds)",
                        null, null, null));
            } else if (o instanceof ChannelReader.Out.Part p) {
                log.save(new PostLog.Entry(p.post(), "PART", null, p.what(), "PART OF CALL",
                        p.problem() != null ? p.problem() : "part of the split call above, " + p.seconds() + " s after it",
                        null, p.header().eventId(), null));
            } else if (o instanceof ChannelReader.Out.Joined j) {
                joined(j);
            } else if (o instanceof ChannelReader.Out.GaveUp g) {
                Plan.log("channel split call", g.post().text(), "Not traded: " + g.why() + ".");
                notifier.send("Channel split call not traded: " + g.why() + ".\n\n" + g.post().text(), null);
                log.finish(g.post().eventId(), "REFUSED", Tag.of(g.post().text()), g.understood() + " (split call)", "REFUSED",
                        "split call: " + g.why(), null);
            }
        }
    }

    /** The decision saved for a post the channel deleted. */
    public static final String DELETED = "DELETED BY CHANNEL";

    /**
     * The channel deleted a post (owner, 30 Dec 2026). A call not bought yet is cancelled; a bought call keeps its trade
     * and stop. Nothing is removed: the post and the call are marked with the time, and the delete is saved too.
     */
    private void deleted(ChannelPost post) {
        java.util.Optional<PostLog.Original> o = log.original(post.channelId(), post.messageId());
        Instant at = engine.clockNow();
        String reason;
        java.util.UUID callId = null;
        if (o.isEmpty()) {
            reason = "a post that was never read";
        } else {
            log.markDeleted(o.get().eventId(), at);
            if (o.get().callId() != null && "CALL".equals(o.get().kind()) && !REPEAT.equals(o.get().decision())) {
                callId = o.get().callId();
                reason = engine.onChannelDelete(callId);
                notifier.send("The channel deleted a call: " + reason, null);
            } else {
                reason = "not a call that was followed; recorded";
            }
        }
        Plan.log("deleted channel post", "message " + post.messageId(), reason + ".");
        log.save(new PostLog.Entry(post, "DELETE", null, "deleted message " + post.messageId(), DELETED, reason, callId,
                o.map(PostLog.Original::eventId).orElse(null), null));
    }

    private void single(ChannelPost post, Result result) {
        if (post.kind().equals("DELETE")) {
            deleted(post);
            return;
        }
        String text = post.text();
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
        if (result instanceof Result.Ignored || result instanceof Result.Incomplete) {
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
                TradingEngine.Accepted a = engine.acceptChannel(buy, text, post.postedAt());
                notifier.send("Channel call " + buy.symbol() + ": " + a.message(), null);
                log.save(new PostLog.Entry(post, "CALL", buy.tag(), understood, a.watchOnly() ? "WATCH ONLY" : "ACCEPTED",
                        a.message(), a.callId(), null, null));
                engine.notePost(post.eventId(), a.callId(), "call", post.postedAt());
            } catch (TradingEngine.Repeat e) {
                notifier.send("Channel call " + buy.symbol() + " again: " + e.getMessage(), null);
                // Linked to the open call, so replies to this post ("Sl hit", "Active") find it.
                log.save(new PostLog.Entry(post, "CALL", buy.tag(), understood, REPEAT, e.getMessage(), e.callId, null, null));
            } catch (CallPilotException e) {
                notifier.send("Channel post not used: " + e.getMessage() + "\n\n" + text, null);
                log.save(new PostLog.Entry(post, "CALL", buy.tag(), understood, "REFUSED", e.getMessage(), null, null, null));
            }
        }
    }

    /** The decision saved for the same option called again while its trade is open. */
    public static final String REPEAT = "REPEAT, NOT TRADED";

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

    private void joined(ChannelReader.Out.Joined j) {
        ChannelPost header = j.post();
        Command.Buy buy = j.buy();
        String understood = PostLog.describe(buy) + " (joined from " + j.posts() + " posts)";
        Plan.log("channel split call", j.text(), engine.plan(buy, header.postedAt()));
        try {
            // The freshness check counts from the first post's time.
            TradingEngine.Accepted a = engine.acceptChannel(buy, j.text(), header.postedAt());
            notifier.send("Channel call " + buy.symbol() + " (joined from " + j.posts() + " posts): " + a.message(), null);
            log.finish(header.eventId(), "CALL", buy.tag(), understood, a.watchOnly() ? "WATCH ONLY" : "ACCEPTED", a.message(),
                    a.callId());
            engine.notePost(header.eventId(), a.callId(), "call", header.postedAt());
        } catch (TradingEngine.Repeat e) {
            notifier.send("Channel call " + buy.symbol() + " again: " + e.getMessage(), null);
            log.finish(header.eventId(), "CALL", buy.tag(), understood, REPEAT, e.getMessage(), e.callId);
        } catch (CallPilotException e) {
            notifier.send("Channel post not used: " + e.getMessage() + "\n\n" + j.text(), null);
            log.finish(header.eventId(), "CALL", buy.tag(), understood, "REFUSED", e.getMessage(), null);
        }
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
        if (result instanceof Result.Incomplete i) {
            return i.understood();
        }
        return result instanceof Result.Refused r ? r.understood() : "";
    }
}
