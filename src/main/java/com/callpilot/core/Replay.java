package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Replays a finished day's calls through every rule with the saved live prices (the tape), 1 lot each, using only
 * prices after each post (owner, 29 Dec 2026). Results are marked "replay" and kept apart from the live results. When
 * the prices a rule needs were not saved, its result is UNKNOWN: never an estimate.
 *
 * The buy for the exit rules is the first saved price inside the whole entry within the entry time, when the tape
 * covers the time from the post; otherwise the real live buy, when the tape starts at it (then every price before it
 * was outside the entry). The entry tests need the prices from the post, so without them they are UNKNOWN.
 */
public final class Replay {
    /** The account's handling now: T1, and NOT ACTIVE cancels a call not bought yet or sells at the live price. */
    public static final String T1_NOT_ACTIVE = "T1 + NOT ACTIVE exit";
    /** What following the channel's "SL UPDATE" would have done (it is never followed). */
    public static final String T1_SL_UPDATE = "T1 + SL UPDATE (what if)";

    public enum Kind { BOUGHT, NOT_BOUGHT, UNKNOWN }

    public record Outcome(String rule, Kind kind, BigDecimal net, String detail) {}

    public record CallReplay(TradeCall call, List<Outcome> outcomes) {}

    /** One line of the table: a rule's replayed result today and over all days. */
    public record Line(String rule, BigDecimal today, int todayBought, int todayUnknown, BigDecimal total, int totalBought,
                       int totalUnknown, int calls) {}

    private Replay() {
    }

    /** The names of the rows, in order: every exit rule and entry test, then T1 with the NOT ACTIVE exit. */
    public static List<String> rules() {
        List<String> names = new ArrayList<>(Arrays.stream(ExitRule.values()).map(Enum::name).toList());
        names.add(T1_NOT_ACTIVE);
        names.add(T1_SL_UPDATE);
        return names;
    }

    public static CallReplay of(TradeCall c, List<ClaimCheck.Tick> tape, List<ClaimCheck.Post> posts, Settings s) {
        Instant posted = c.postedAt != null ? c.postedAt : c.createdAt;
        List<ClaimCheck.Tick> after = tape.stream().filter(t -> !t.at().isBefore(posted)).toList();
        boolean fromPost = !after.isEmpty() && !after.get(0).at().isAfter(posted.plus(ClaimCheck.COVERED_WITHIN));
        BigDecimal[] w = ClaimCheck.window(c, s);
        List<BigDecimal> targets = c.targets == null || c.targets.isEmpty() ? List.of(c.target) : c.targets;
        BigDecimal t1 = targets.get(0);
        Instant activeAt = c.activeAt != null ? c.activeAt : said(posts, "active");
        Instant notActiveAt = c.notActiveAt != null ? c.notActiveAt : said(posts, "not active");
        Instant entryUntil = posted.plus(Duration.ofMinutes(s.entryExpiryMinutes()));

        // The buy for the exit rules.
        Integer buy = null;
        String unknown = null;
        if (fromPost) {
            for (int i = 0; i < after.size(); i++) {
                ClaimCheck.Tick t = after.get(i);
                if (t.at().isAfter(entryUntil) || t.price().compareTo(c.stopLoss) <= 0 || t.price().compareTo(t1) >= 0) {
                    break;
                }
                if (inside(t.price(), w)) {
                    buy = i;
                    break;
                }
            }
        } else if (c.boughtAt != null && !after.isEmpty()
                && !after.get(0).at().isAfter(c.boughtAt.plus(ClaimCheck.COVERED_WITHIN))) {
            buy = 0;
        } else {
            unknown = after.isEmpty() ? "no prices saved after the post" : "prices were saved only from "
                    + after.get(0).at() + ", not from the post";
        }

        List<Outcome> out = new ArrayList<>();
        for (ExitRule rule : ExitRule.values()) {
            if (rule.entryTest) {
                if (!fromPost) {
                    out.add(new Outcome(rule.name(), Kind.UNKNOWN, null, "needs the prices from the post, which were not saved"));
                } else {
                    Integer at = rule == ExitRule.ENTRY_ACTIVE ? activeEntry(after, activeAt, notActiveAt, w, c.stopLoss, t1)
                            : crossEntry(after, entryUntil, notActiveAt, c.entry, w, c.stopLoss, t1);
                    String none = rule == ExitRule.ENTRY_ACTIVE && activeAt == null ? "no ACTIVE post" : "its entry never came";
                    out.add(at == null ? new Outcome(rule.name(), Kind.NOT_BOUGHT, BigDecimal.ZERO, none)
                            : run(c, rule, rule.name(), after, at, null, targets));
                }
            } else if (unknown != null) {
                out.add(new Outcome(rule.name(), Kind.UNKNOWN, null, unknown));
            } else if (buy == null) {
                out.add(new Outcome(rule.name(), Kind.NOT_BOUGHT, BigDecimal.ZERO, "the price never came into the entry"));
            } else {
                out.add(run(c, rule, rule.name(), after, buy, null, targets));
            }
        }
        if (unknown != null) {
            out.add(new Outcome(T1_NOT_ACTIVE, Kind.UNKNOWN, null, unknown));
        } else if (buy == null || (notActiveAt != null && notActiveAt.isBefore(after.get(buy).at()))) {
            out.add(new Outcome(T1_NOT_ACTIVE, Kind.NOT_BOUGHT, BigDecimal.ZERO,
                    buy == null ? "the price never came into the entry" : "NOT ACTIVE came before the buy: cancelled"));
        } else {
            out.add(run(c, ExitRule.T1, T1_NOT_ACTIVE, after, buy, notActiveAt, targets));
        }
        if (c.slUpdateTo == null) {
            out.add(new Outcome(T1_SL_UPDATE, Kind.NOT_BOUGHT, BigDecimal.ZERO, "no SL UPDATE recorded"));
        } else if (unknown != null) {
            out.add(new Outcome(T1_SL_UPDATE, Kind.UNKNOWN, null, unknown));
        } else if (buy == null) {
            out.add(new Outcome(T1_SL_UPDATE, Kind.NOT_BOUGHT, BigDecimal.ZERO, "the price never came into the entry"));
        } else {
            out.add(slUpdate(c, after, buy, targets));
        }
        return new CallReplay(c, out);
    }

    /** One lot from tape[from], managed by the rule on every later price; sold at notActiveAt's live price if given. */
    private static Outcome run(TradeCall c, ExitRule rule, String row, List<ClaimCheck.Tick> tape, int from,
                               Instant notActiveAt, List<BigDecimal> targets) {
        ClaimCheck.Tick b = tape.get(from);
        LocalDate day = c.tradeDate;
        Position p = Position.open(false, rule, c.lotSize(), b.price(), rule.startStop(b.price(), c.stopLoss, targets.get(0)),
                targets, BigDecimal.ZERO, c.lotSize(), c.chargeKind(), day);
        BigDecimal last = b.price();
        for (int i = from + 1; i < tape.size() && p.isOpen(); i++) {
            ClaimCheck.Tick t = tape.get(i);
            if (notActiveAt != null && !t.at().isBefore(notActiveAt)) {
                p.sell(p.openQuantity, last, "Channel: NOT ACTIVE", notActiveAt);
                break;
            }
            p.onPrice(t.price(), t.at());
            last = t.price();
        }
        if (p.isOpen() && notActiveAt != null) {
            p.sell(p.openQuantity, last, "Channel: NOT ACTIVE", notActiveAt);
        }
        if (p.isOpen()) {
            ClaimCheck.Tick end = tape.get(tape.size() - 1);
            p.sell(p.openQuantity, end.price(), "Last saved price (square-off)", end.at());
        }
        return new Outcome(row, Kind.BOUGHT, p.net(),
                "bought " + TradingEngine.rupees(b.price()) + ", sold " + TradingEngine.rupees(p.lastSellPrice) + " (" + p.exitReason + ")");
    }

    /** T1 with its stop set to the SL UPDATE from the time it was posted, even if further away (what following it does). */
    private static Outcome slUpdate(TradeCall c, List<ClaimCheck.Tick> tape, int from, List<BigDecimal> targets) {
        ClaimCheck.Tick b = tape.get(from);
        Position p = Position.open(false, ExitRule.T1, c.lotSize(), b.price(), c.stopLoss, targets, BigDecimal.ZERO,
                c.lotSize(), c.chargeKind(), c.tradeDate);
        boolean moved = false;
        for (int i = from + 1; i < tape.size() && p.isOpen(); i++) {
            ClaimCheck.Tick t = tape.get(i);
            if (!moved && !t.at().isBefore(c.slUpdateAt)) {
                p.stop = c.slUpdateTo;
                moved = true;
            }
            p.onPrice(t.price(), t.at());
        }
        if (p.isOpen()) {
            ClaimCheck.Tick end = tape.get(tape.size() - 1);
            p.sell(p.openQuantity, end.price(), "Last saved price (square-off)", end.at());
        }
        return new Outcome(T1_SL_UPDATE, Kind.BOUGHT, p.net(), "bought " + TradingEngine.rupees(b.price()) + ", sold "
                + TradingEngine.rupees(p.lastSellPrice) + " (" + p.exitReason + "); stop moved to "
                + TradingEngine.rupees(c.slUpdateTo) + (c.slUpdateTo.compareTo(c.stopLoss) < 0 ? ", further away" : ""));
    }

    /** The current price when ACTIVE was posted (the last saved one), then later ones, for 30 minutes. */
    private static Integer activeEntry(List<ClaimCheck.Tick> tape, Instant activeAt, Instant notActiveAt, BigDecimal[] w,
                                       BigDecimal stop, BigDecimal t1) {
        if (activeAt == null) {
            return null;
        }
        Instant until = activeAt.plus(TradingEngine.ACTIVE_TEST_WINDOW);
        int start = -1;
        for (int i = 0; i < tape.size() && !tape.get(i).at().isAfter(activeAt); i++) {
            start = i;
        }
        for (int i = Math.max(start, 0); i < tape.size() && !tape.get(i).at().isAfter(until); i++) {
            ClaimCheck.Tick t = tape.get(i);
            if (notActiveAt != null && !t.at().isBefore(notActiveAt)) {
                return null;
            }
            BigDecimal p = t.price();
            if (inside(p, w) && p.compareTo(stop) > 0 && p.compareTo(t1) < 0) {
                return i;
            }
        }
        return null;
    }

    private static Integer crossEntry(List<ClaimCheck.Tick> tape, Instant until, Instant notActiveAt, BigDecimal entry,
                                      BigDecimal[] w, BigDecimal stop, BigDecimal t1) {
        boolean below = false;
        for (int i = 0; i < tape.size() && tape.get(i).at().isBefore(until); i++) {
            ClaimCheck.Tick t = tape.get(i);
            if (notActiveAt != null && !t.at().isBefore(notActiveAt)) {
                return null;
            }
            BigDecimal p = t.price();
            if (p.compareTo(entry) < 0) {
                below = true;
            } else if (below && p.compareTo(w[1]) <= 0 && p.compareTo(stop) > 0 && p.compareTo(t1) < 0) {
                return i;
            }
        }
        return null;
    }

    /** When the channel first said exactly this ("active" or "not active") about the call, from the saved posts. */
    private static Instant said(List<ClaimCheck.Post> posts, String what) {
        for (ClaimCheck.Post p : posts) {
            if (p.said() != null && Arrays.asList(p.said().split(", ")).contains(what)) {
                return p.at();
            }
        }
        return null;
    }

    private static boolean inside(BigDecimal price, BigDecimal[] w) {
        return price.compareTo(w[0]) >= 0 && price.compareTo(w[1]) <= 0;
    }

    /** One line per rule: today's replayed result and the total over all replayed days. */
    public static List<Line> table(List<CallReplay> all, LocalDate today) {
        Map<String, Line> lines = new LinkedHashMap<>();
        for (String r : rules()) {
            lines.put(r, new Line(r, BigDecimal.ZERO, 0, 0, BigDecimal.ZERO, 0, 0, 0));
        }
        for (CallReplay cr : all) {
            boolean isToday = cr.call().tradeDate.equals(today);
            for (Outcome o : cr.outcomes()) {
                Line l = lines.get(o.rule());
                boolean bought = o.kind() == Kind.BOUGHT;
                boolean unknown = o.kind() == Kind.UNKNOWN;
                BigDecimal net = bought ? o.net() : BigDecimal.ZERO;
                lines.put(o.rule(), new Line(l.rule(),
                        isToday ? l.today().add(net) : l.today(), l.todayBought() + (isToday && bought ? 1 : 0),
                        l.todayUnknown() + (isToday && unknown ? 1 : 0),
                        l.total().add(net), l.totalBought() + (bought ? 1 : 0), l.totalUnknown() + (unknown ? 1 : 0),
                        l.calls() + 1));
            }
        }
        return List.copyOf(lines.values());
    }
}
