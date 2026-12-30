package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * A call replayed on 1-minute candles (owner, 30 Dec 2026), for calls that were missed live. APPROXIMATE, FROM
 * CANDLES: never part of the account. Only minutes that start after the post's minute are used, so no price from
 * before the post. Inside a minute the price is taken to go open, low, high, close, so when a stop and a target fall in
 * the same minute the stop counts first. A stop crossed inside a minute sells at the stop (strictly below it after
 * target 1 for LOCK and SAFE_LOCK); a minute that opens through the stop sells at its open. Square-off at 15:10.
 */
public final class CandleReplay {
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    public static final LocalTime SQUARE_OFF = LocalTime.of(15, 10);
    private static final BigDecimal TICK = new BigDecimal("0.05");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** One minute, starting at start. */
    public record Candle(Instant start, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {
        List<BigDecimal> path() {
            return List.of(open, low, high, close);
        }
    }

    public record RuleResult(ExitRule rule, BigDecimal buy, BigDecimal sell, Instant soldAt, String reason, BigDecimal net) {}

    /**
     * entry: whether and when the entry price was really there after the post; bought null when it never was.
     * targets: for each target, whether the price reached it after the post (and when).
     */
    public record Report(String call, BigDecimal from, BigDecimal to, String entry, Instant boughtAt, BigDecimal bought,
                         List<String> targets, List<RuleResult> rules) {
        public String text() {
            StringBuilder b = new StringBuilder("APPROXIMATE, FROM CANDLES (not part of the account)\n").append(call)
                    .append("\n  entry window ").append(from.toPlainString()).append(" to ").append(to.toPlainString())
                    .append(": ").append(entry);
            for (String t : targets) {
                b.append("\n  ").append(t);
            }
            for (RuleResult r : rules) {
                b.append("\n  ").append(String.format("%-10s", r.rule().name())).append(" bought ").append(r.buy().toPlainString())
                        .append(", sold ").append(r.sell().toPlainString()).append(" at ").append(time(r.soldAt()))
                        .append(" (").append(r.reason()).append("), 1 lot after charges ").append(TradingEngine.rupees(r.net()));
            }
            return b.toString();
        }
    }

    private CandleReplay() {
    }

    static String time(Instant t) {
        return t == null ? "-" : LocalTime.ofInstant(t, IST).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** The entry window the engine would use for this call. */
    static BigDecimal[] window(Command.Buy c, Settings s) {
        if (c.entryHigh() != null) {
            return new BigDecimal[] {c.entry(), c.entryHigh()};
        }
        BigDecimal pct = c.above() ? s.aboveMaxPercent() : s.optionEntryTolerancePercent();
        BigDecimal up = c.entry().multiply(pct).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        BigDecimal down = c.above() ? BigDecimal.ZERO
                : c.entry().multiply(s.optionEntryTolerancePercent()).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        return new BigDecimal[] {c.entry().subtract(down), c.entry().add(up)};
    }

    public static Report of(String name, Command.Buy c, int lot, Charges.Kind kind, Instant posted, List<Candle> all,
                            Settings s, List<ExitRule> rules) {
        Instant firstMinute = posted.truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofMinutes(1));
        List<Candle> after = all.stream().filter(k -> !k.start().isBefore(firstMinute)).toList();
        BigDecimal[] w = window(c, s);
        List<BigDecimal> targets = c.targets().isEmpty() ? List.of(c.target()) : c.targets();
        BigDecimal t1 = targets.get(0);
        Instant deadline = posted.plus(Duration.ofMinutes(s.entryExpiryMinutes()));

        // The buy: the first price inside the window, along the path of each minute.
        int candle = -1, point = -1;
        BigDecimal bought = null;
        String entry = null;
        search:
        for (int i = 0; i < after.size() && after.get(i).start().isBefore(deadline); i++) {
            List<BigDecimal> path = after.get(i).path();
            BigDecimal prev = null;
            for (int k = 0; k < path.size(); k++) {
                BigDecimal p = path.get(k);
                BigDecimal hit = null;
                if (prev != null && !inside(prev, w)) {
                    if (prev.compareTo(w[1]) > 0 && p.compareTo(w[1]) <= 0) {
                        hit = w[1];
                    } else if (prev.compareTo(w[0]) < 0 && p.compareTo(w[0]) >= 0) {
                        hit = w[0];
                    }
                }
                if (hit == null && inside(p, w)) {
                    hit = p;
                }
                if (hit != null) {
                    bought = hit;
                    candle = i;
                    point = k;
                    break search;
                }
                if (p.compareTo(c.stopLoss()) <= 0) {
                    entry = "not bought: the price was at or below the stop loss at " + time(after.get(i).start()) + " before the entry";
                    break search;
                }
                if (p.compareTo(t1) >= 0) {
                    entry = "not bought: the price reached target 1 at " + time(after.get(i).start()) + " before the entry";
                    break search;
                }
                prev = p;
            }
        }
        Instant boughtAt = candle >= 0 ? after.get(candle).start() : null;
        if (bought != null) {
            entry = "available: bought at " + bought.toPlainString() + " in the minute from " + time(boughtAt);
        } else if (entry == null) {
            entry = after.isEmpty() ? "unknown: no candles after the post"
                    : "not available: the price did not come into the window within " + s.entryExpiryMinutes() + " minutes";
        }

        List<String> reached = new ArrayList<>();
        for (int t = 0; t < targets.size(); t++) {
            BigDecimal target = targets.get(t);
            Candle first = after.stream().filter(k -> k.high().compareTo(target) >= 0).findFirst().orElse(null);
            BigDecimal highest = after.stream().map(Candle::high).reduce(BigDecimal::max).orElse(null);
            reached.add("target " + (t + 1) + " " + target.toPlainString() + ": " + (first != null
                    ? "reached in the minute from " + time(first.start()) + (boughtAt != null && first.start().isBefore(boughtAt)
                    ? " (before the buy)" : "") : "not reached" + (highest == null ? "" : " (highest " + highest.toPlainString() + ")")));
        }

        List<RuleResult> results = new ArrayList<>();
        if (bought != null) {
            LocalDate day = LocalDate.ofInstant(boughtAt, IST);
            for (ExitRule rule : rules) {
                Position p = Position.open(false, rule, lot, bought, rule.startStop(bought, c.stopLoss(), t1), targets,
                        BigDecimal.ZERO, lot, kind, day);
                Instant soldAt = null;
                BigDecimal prev = bought;
                outer:
                for (int i = candle; i < after.size(); i++) {
                    Candle k = after.get(i);
                    if (!LocalTime.ofInstant(k.start(), IST).isBefore(SQUARE_OFF)) {
                        p.sell(p.openQuantity, k.open(), "Square-off 15:10", k.start());
                        soldAt = k.start();
                        break;
                    }
                    List<BigDecimal> path = k.path();
                    for (int j = i == candle ? point + 1 : 0; j < path.size(); j++) {
                        BigDecimal next = path.get(j);
                        if (j > 0) {
                            BigDecimal trigger = crossed(p, prev, next);
                            if (trigger != null) {
                                p.onPrice(trigger, k.start());
                            }
                        }
                        if (p.isOpen()) {
                            p.onPrice(next, k.start());
                        }
                        prev = next;
                        if (!p.isOpen()) {
                            soldAt = k.start();
                            break outer;
                        }
                    }
                }
                if (p.isOpen()) {
                    Candle last = after.get(after.size() - 1);
                    p.sell(p.openQuantity, last.close(), "Last candle", last.start());
                    soldAt = last.start();
                }
                results.add(new RuleResult(rule, bought, p.lastSellPrice, soldAt, p.exitReason, p.net()));
            }
        }
        return new Report(name, w[0], w[1], entry, boughtAt, bought, reached, results);
    }

    /** The price at which a fall from prev to next inside one minute crosses the stop, or null when it does not. */
    private static BigDecimal crossed(Position p, BigDecimal prev, BigDecimal next) {
        if (!p.isOpen() || next.compareTo(prev) >= 0) {
            return null;
        }
        List<BigDecimal> levels = p.targets.isEmpty() ? List.of(p.target) : p.targets;
        boolean strict = (p.rule == ExitRule.LOCK || p.rule == ExitRule.SAFE_LOCK)
                && (p.high.compareTo(levels.get(0)) >= 0 || p.stop.compareTo(levels.get(0)) >= 0);
        BigDecimal at = strict ? p.stop.subtract(TICK) : p.stop;
        return prev.compareTo(at) > 0 && next.compareTo(at) <= 0 ? at : null;
    }

    private static boolean inside(BigDecimal p, BigDecimal[] w) {
        return p.compareTo(w[0]) >= 0 && p.compareTo(w[1]) <= 0;
    }
}
