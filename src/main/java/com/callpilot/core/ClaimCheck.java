package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks the channel's claims against our own saved live prices (the tape), using only prices after the call was
 * posted (owner, 29 Dec 2026). Every answer is YES, NO or UNKNOWN: UNKNOWN when the prices needed were not saved
 * (for example the tape started later than the post), never an estimate.
 */
public final class ClaimCheck {
    /** The tape must start within this time of the post to count as covering it. */
    public static final Duration COVERED_WITHIN = Duration.ofSeconds(60);

    public enum Verdict { YES, NO, UNKNOWN }

    public record Tick(Instant at, BigDecimal price) {}

    /** One channel update about the call, with what it claimed (null: not claimed). */
    public record Post(Instant at, String said, BigDecimal price, BigDecimal from, BigDecimal to, Integer targetsDone,
                       boolean allTargets, boolean slHit) {}

    public record Line(Post post, Verdict verdict, String detail) {}

    public record Result(TradeCall call, Instant postedAt, BigDecimal entryLow, BigDecimal entryHigh, boolean covered,
                         Instant tapeFrom, Verdict entryAvailable, String entryDetail, List<Line> claims) {}

    private ClaimCheck() {
    }

    public static Result of(TradeCall call, List<Tick> tape, List<Post> posts, Settings settings) {
        Instant posted = call.postedAt != null ? call.postedAt : call.createdAt;
        BigDecimal[] w = window(call, settings);
        List<Tick> after = tape.stream().filter(t -> !t.at().isBefore(posted)).toList();
        Instant from = after.isEmpty() ? null : after.get(0).at();
        boolean covered = from != null && !from.isAfter(posted.plus(COVERED_WITHIN));

        Instant entryUntil = posted.plus(Duration.ofMinutes(settings.entryExpiryMinutes()));
        Tick inEntry = after.stream().filter(t -> !t.at().isAfter(entryUntil) && inside(t.price(), w)).findFirst().orElse(null);
        Verdict entry;
        String entryDetail;
        if (inEntry != null) {
            entry = Verdict.YES;
            entryDetail = TradingEngine.rupees(inEntry.price()) + " after " + minutes(posted, inEntry.at());
        } else if (covered) {
            entry = Verdict.NO;
            entryDetail = "no saved price inside the entry within " + settings.entryExpiryMinutes() + " minutes";
        } else {
            entry = Verdict.UNKNOWN;
            entryDetail = from == null ? "no prices saved after the post"
                    : "prices saved only from " + minutes(posted, from) + " after the post";
        }

        List<Line> lines = new ArrayList<>();
        List<BigDecimal> targets = call.targets == null || call.targets.isEmpty() ? List.of(call.target) : call.targets;
        for (Post p : posts) {
            List<Tick> upTo = after.stream().filter(t -> !t.at().isAfter(p.at())).toList();
            lines.add(line(p, upTo, covered, targets, call.stopLoss));
        }
        return new Result(call, posted, w[0], w[1], covered, from, entry, entryDetail, lines);
    }

    private static Line line(Post p, List<Tick> ticks, boolean covered, List<BigDecimal> targets, BigDecimal stop) {
        BigDecimal high = ticks.stream().map(Tick::price).max(BigDecimal::compareTo).orElse(null);
        BigDecimal low = ticks.stream().map(Tick::price).min(BigDecimal::compareTo).orElse(null);
        String range = high == null ? "no saved prices" : "our prices " + TradingEngine.rupees(low) + " to " + TradingEngine.rupees(high);
        if (p.from() != null && p.to() != null) {
            // "60 to 90": a buy at 60 or lower, then 90 or higher later.
            BigDecimal bestLow = null;
            boolean possible = false;
            for (Tick t : ticks) {
                if (t.price().compareTo(p.from()) <= 0) {
                    bestLow = bestLow == null ? t.price() : bestLow.min(t.price());
                }
                if (bestLow != null && t.price().compareTo(p.to()) >= 0) {
                    possible = true;
                    break;
                }
            }
            return new Line(p, verdict(possible, covered), range);
        }
        if (p.allTargets() || p.targetsDone() != null) {
            int n = p.allTargets() ? targets.size() : Math.min(p.targetsDone(), targets.size());
            BigDecimal target = targets.get(n - 1);
            return new Line(p, verdict(high != null && high.compareTo(target) >= 0, covered),
                    "target " + n + " is " + TradingEngine.rupees(target) + "; " + range);
        }
        if (p.slHit()) {
            return new Line(p, verdict(low != null && low.compareTo(stop) <= 0, covered),
                    "stop loss " + TradingEngine.rupees(stop) + "; " + range);
        }
        if (p.price() != null) {
            return new Line(p, verdict(high != null && high.compareTo(p.price()) >= 0, covered), range);
        }
        return new Line(p, Verdict.UNKNOWN, "nothing to check (" + range + ")");
    }

    /** YES when the prices show it; NO only when the prices cover the whole time from the post. */
    private static Verdict verdict(boolean seen, boolean covered) {
        return seen ? Verdict.YES : covered ? Verdict.NO : Verdict.UNKNOWN;
    }

    private static boolean inside(BigDecimal price, BigDecimal[] w) {
        return price.compareTo(w[0]) >= 0 && price.compareTo(w[1]) <= 0;
    }

    /** The whole entry: a range, "++" up to aboveMaxPercent, or a plain entry within the option tolerance. */
    static BigDecimal[] window(TradeCall c, Settings s) {
        if (c.entryHigh != null) {
            return new BigDecimal[] {c.entry, c.entryHigh};
        }
        BigDecimal tol = c.isOption() ? s.optionEntryTolerancePercent() : s.entryTolerancePercent();
        BigDecimal up = c.entry.multiply(c.entryAbove && c.isOption() ? s.aboveMaxPercent() : tol)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal down = c.entryAbove ? BigDecimal.ZERO : c.entry.multiply(tol).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        return new BigDecimal[] {c.entry.subtract(down), c.entry.add(up)};
    }

    private static String minutes(Instant from, Instant to) {
        long s = Duration.between(from, to).getSeconds();
        return s < 60 ? s + " s" : (s / 60) + " min " + (s % 60) + " s";
    }
}
