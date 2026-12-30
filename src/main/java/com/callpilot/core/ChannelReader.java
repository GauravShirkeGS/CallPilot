package com.callpilot.core;

import com.callpilot.core.ChannelPostParser.Result;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Reads channel posts in order and says what each one is, without trading: a call, an update, a refusal, or a call
 * split over several posts (owner, 29 and 30 Dec 2026). Any option call with its name, strike, CE/PE and entry but no
 * target and/or stop loss waits up to {@link #WAIT} from its post for the missing parts, in any order, from the next
 * posts or replies to it. The joined call is read again like one post, so the same strict checks apply. Nothing is
 * bought before the stop loss is known. Refused when the same part comes twice, another call or an update comes in
 * between, one of its posts is edited, or the parts do not all come in time.
 */
public final class ChannelReader {
    public static final Duration WAIT = Duration.ofSeconds(60);

    public sealed interface Out {
        ChannelPost post();

        /** A post read on its own. */
        record Read(ChannelPost post, Result result) implements Out {}

        /** A call waiting for its missing parts. */
        record Waiting(ChannelPost post, String understood, String missing) implements Out {}

        /** A part of the waiting call: what it gives, the call's first post, seconds after it, and a note if refused. */
        record Part(ChannelPost post, String what, ChannelPost header, long seconds, String problem) implements Out {}

        /** The waiting call, now complete: post is its first post. */
        record Joined(ChannelPost post, Command.Buy buy, String text, int posts) implements Out {}

        /** The waiting call, given up: post is its first post. */
        record GaveUp(ChannelPost post, String why, String understood) implements Out {}
    }

    private static final class Pending {
        final ChannelPost header;
        final String understood;
        boolean needTargets;
        boolean needStop;
        final List<ChannelPost> parts = new ArrayList<>();
        final Set<Long> messages = new HashSet<>();

        Pending(ChannelPost header, Result.Incomplete i) {
            this.header = header;
            this.understood = i.understood();
            this.needTargets = i.needTargets();
            this.needStop = i.needStop();
            messages.add(header.messageId());
        }

        String missing() {
            return needTargets && needStop ? "targets and stop loss" : needTargets ? "targets" : "stop loss";
        }
    }

    private final ChannelPostParser parser = new ChannelPostParser();
    private Pending pending;

    /** True while a call waits for its parts. */
    public synchronized boolean waiting() {
        return pending != null;
    }

    /** Gives up a waiting call whose parts did not all come within WAIT of its first post. */
    public synchronized List<Out> expire(Instant now) {
        List<Out> out = new ArrayList<>();
        if (pending != null && pending.header.postedAt() != null && now.isAfter(pending.header.postedAt().plus(WAIT))) {
            out.add(giveUp("the " + pending.missing() + " did not come within " + WAIT.toSeconds() + " seconds"));
        }
        return out;
    }

    public synchronized List<Out> onPost(ChannelPost post) {
        List<Out> out = new ArrayList<>();
        if (post.postedAt() != null) {
            out.addAll(expire(post.postedAt()));
        }
        if (post.kind().equals("DELETE")) {
            if (pending != null && pending.messages.contains(post.messageId())) {
                out.add(giveUp("one of its posts was deleted by the channel"));
            }
            out.add(new Out.Read(post, new Result.Ignored()));
            return out;
        }
        boolean edit = post.kind().equals("EDIT");
        if (edit && pending != null && pending.messages.contains(post.messageId())) {
            out.add(giveUp("one of its posts was edited"));
        }
        if (!edit && pending != null && part(post, out)) {
            return out;
        }
        Result r = parser.parse(post.text());
        if (pending != null && !(r instanceof Result.Ignored)) {
            out.add(giveUp(r instanceof Result.Update
                    ? "an update came before its " + pending.missing() + " came, so it is not clear"
                    : "another call came before its " + pending.missing() + " came"));
        }
        if (!edit && r instanceof Result.Incomplete i) {
            pending = new Pending(post, i);
            out.add(new Out.Waiting(post, i.understood(), pending.missing()));
        } else {
            out.add(new Out.Read(post, r));
        }
        return out;
    }

    /** Takes post as a part of the waiting call when it is one. */
    private boolean part(ChannelPost post, List<Out> out) {
        ChannelPostParser.Piece piece = ChannelPostParser.piece(post.text());
        ChannelPost header = pending.header;
        if (piece == null || post.channelId() != header.channelId()
                || (post.replyTo() != null && post.replyTo() != header.messageId())) {
            return false;
        }
        String what = piece.targets() && piece.stop() ? "targets and stop loss" : piece.targets() ? "targets" : "stop loss";
        long seconds = header.postedAt() == null || post.postedAt() == null ? 0
                : Duration.between(header.postedAt(), post.postedAt()).getSeconds();
        if ((piece.targets() && !pending.needTargets) || (piece.stop() && !pending.needStop)) {
            out.add(new Out.Part(post, what, header, seconds, "the same part came twice"));
            out.add(giveUp("the " + (piece.targets() && !pending.needTargets ? "targets" : "stop loss") + " came twice"));
            return true;
        }
        pending.needTargets &= !piece.targets();
        pending.needStop &= !piece.stop();
        pending.parts.add(post);
        pending.messages.add(post.messageId());
        out.add(new Out.Part(post, what, header, seconds, null));
        if (!pending.needTargets && !pending.needStop) {
            Pending p = pending;
            pending = null;
            StringBuilder text = new StringBuilder(p.header.text());
            for (ChannelPost part : p.parts) {
                text.append('\n').append(part.text());
            }
            Result r = parser.parseJoined(text.toString());
            if (r instanceof Result.Call c) {
                out.add(new Out.Joined(p.header, c.buy(), text.toString(), 1 + p.parts.size()));
            } else {
                out.add(new Out.GaveUp(p.header, r instanceof Result.Refused f ? f.why() : "the joined call is not clear",
                        p.understood));
            }
        }
        return true;
    }

    /** Calls understood in these posts (read in order, no trades), by day in zone: for older history. */
    public static java.util.Map<java.time.LocalDate, Integer> callsByDay(List<ChannelPost> posts, java.time.ZoneId zone) {
        ChannelReader reader = new ChannelReader();
        java.util.Map<java.time.LocalDate, Integer> days = new java.util.TreeMap<>();
        List<Out> outs = new ArrayList<>();
        for (ChannelPost p : posts) {
            outs.addAll(reader.onPost(p));
        }
        outs.addAll(reader.expire(Instant.MAX));
        for (Out o : outs) {
            boolean call = o instanceof Out.Joined || (o instanceof Out.Read r && r.result() instanceof Result.Call);
            if (call && o.post().postedAt() != null) {
                days.merge(java.time.LocalDate.ofInstant(o.post().postedAt(), zone), 1, Integer::sum);
            }
        }
        return days;
    }

    private Out giveUp(String why) {
        Pending p = pending;
        pending = null;
        return new Out.GaveUp(p.header, why, p.understood);
    }
}
