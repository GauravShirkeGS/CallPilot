package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The day's summary (owner, 28 Dec 2026), sent once per trading day at 15:35, also when there were no trades. If the
 * app was off then, it is sent at the next start, marked as late. Only results and words: it never trades.
 */
public final class DailySummary {
    public static final LocalTime AT = LocalTime.of(15, 35);
    /** Sent later than this after AT counts as late. */
    private static final LocalTime LATE_AFTER = LocalTime.of(15, 40);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH);

    /** What the channel claimed for a call: the lowest "from" and highest "to" of its updates. */
    public record ClaimRange(BigDecimal from, BigDecimal to) {}

    /** A post that was refused or watched only, with the reason. */
    public record Skipped(String decision, String reason) {}

    private DailySummary() {
    }

    /** The trading day whose summary is due now, or null when it was already sent. */
    public static LocalDate due(LocalDateTime now, LocalDate lastSent, Set<LocalDate> holidays) {
        LocalDate day = now.toLocalDate();
        if (!isTradingDay(day, holidays) || now.toLocalTime().isBefore(AT)) {
            day = day.minusDays(1);
            while (!isTradingDay(day, holidays)) {
                day = day.minusDays(1);
            }
        }
        return lastSent != null && !lastSent.isBefore(day) ? null : day;
    }

    public static boolean late(LocalDate day, LocalDateTime now) {
        return now.isAfter(day.atTime(LATE_AFTER));
    }

    static boolean isTradingDay(LocalDate day, Set<LocalDate> holidays) {
        DayOfWeek d = day.getDayOfWeek();
        return d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY && !holidays.contains(day);
    }

    /**
     * calls: every call of the day (account and watch-only). claims: per call. skipped: the day's refused and
     * watch-only posts. accountTotal: the account total now.
     */
    public static String text(LocalDate day, LocalDateTime now, boolean late, List<TradeCall> calls,
                              Map<UUID, ClaimRange> claims, List<Skipped> skipped, BigDecimal accountTotal) {
        StringBuilder b = new StringBuilder("CallPilot summary, ").append(DAY.format(day)).append(" (paper trading)");
        if (late) {
            b.append("\nLATE: the app was off at 15:35. Sent ").append(WHEN.format(now)).append('.');
        }
        List<TradeCall> account = calls.stream().filter(c -> !c.watchOnly && c.main() != null).toList();
        BigDecimal net = BigDecimal.ZERO;
        BigDecimal ourPoints = BigDecimal.ZERO;
        BigDecimal claimedPoints = BigDecimal.ZERO;
        int compared = 0;
        if (account.isEmpty()) {
            b.append("\nNo account trades today.");
        } else {
            b.append("\nAccount trades: ").append(account.size());
            for (TradeCall c : account) {
                Position m = c.main();
                b.append("\n- ").append(c.name()).append(": bought ").append(TradingEngine.rupees(m.buyPrice));
                if (m.isOpen()) {
                    b.append(", still open");
                } else {
                    BigDecimal sold = soldAt(m);
                    b.append(", sold ").append(TradingEngine.rupees(sold)).append(" (").append(m.exitReason).append("), ")
                            .append(signed(m.net()));
                    if (c.unreliable) {
                        b.append(" UNRELIABLE, left out");
                    } else {
                        net = net.add(m.net());
                    }
                    ClaimRange claim = claims.get(c.id);
                    if (claim != null && claim.from() != null && claim.to() != null) {
                        b.append(" · channel claimed ").append(plain(claim.from())).append(" to ").append(plain(claim.to()));
                        if (!c.unreliable) {
                            ourPoints = ourPoints.add(sold.subtract(m.buyPrice));
                            claimedPoints = claimedPoints.add(claim.to().subtract(claim.from()));
                            compared++;
                        }
                    }
                }
            }
        }
        b.append("\nToday after charges: ").append(signed(net)).append(" · account total ").append(TradingEngine.rupees(accountTotal));
        if (compared > 0) {
            b.append("\nOurs against the channel's claims (").append(compared).append(compared == 1 ? " trade" : " trades")
                    .append("): ").append(plain(ourPoints)).append(" points against ").append(plain(claimedPoints));
            if (claimedPoints.signum() > 0) {
                b.append(" (").append(ourPoints.multiply(BigDecimal.valueOf(100)).divide(claimedPoints, 0, RoundingMode.HALF_UP))
                        .append("%)");
            }
        }
        b.append(rules(calls));
        long watched = calls.stream().filter(c -> c.watchOnly).count();
        long refused = skipped.stream().filter(s -> !s.decision().equals("WATCH ONLY")).count();
        b.append("\nWatch only: ").append(watched).append(" · refused posts: ").append(refused);
        Map<String, Integer> reasons = new LinkedHashMap<>();
        skipped.forEach(s -> reasons.merge(s.decision() + ": " + s.reason(), 1, Integer::sum));
        reasons.entrySet().stream().limit(5).forEach(e -> b.append("\n- ").append(e.getKey())
                .append(e.getValue() > 1 ? " (" + e.getValue() + "x)" : ""));
        if (reasons.size() > 5) {
            b.append("\n- and ").append(reasons.size() - 5).append(" more on the dashboard");
        }
        return b.toString();
    }

    /** Each exit rule's result on the day's finished calls, account and watch-only, after charges. */
    private static String rules(List<TradeCall> calls) {
        Map<ExitRule, BigDecimal> net = new EnumMap<>(ExitRule.class);
        Map<ExitRule, Integer> count = new EnumMap<>(ExitRule.class);
        int open = 0;
        for (TradeCall c : calls) {
            if (c.unreliable) {
                continue;
            }
            for (Position p : c.positions) {
                if (p.main) {
                    continue;
                }
                if (p.isOpen()) {
                    open++;
                    continue;
                }
                net.merge(p.rule, p.net(), BigDecimal::add);
                count.merge(p.rule, 1, Integer::sum);
            }
        }
        if (count.isEmpty()) {
            return "\nExit rules: no finished calls today.";
        }
        StringBuilder b = new StringBuilder("\nExit rules today (all bought calls, after charges):");
        for (ExitRule r : ExitRule.values()) {
            b.append("\n- ").append(r.name()).append(": ")
                    .append(count.containsKey(r) ? signed(net.get(r)) + " (" + count.get(r) + ")" : "no finished calls");
        }
        if (open > 0) {
            b.append("\n(").append(open).append(" comparison positions still open, not counted)");
        }
        return b.toString();
    }

    /** The average sale price of a closed position. */
    public static BigDecimal soldAt(Position p) {
        return p.buyPrice.add(p.gross.divide(BigDecimal.valueOf(p.quantity), 2, RoundingMode.HALF_UP));
    }

    private static String signed(BigDecimal v) {
        return (v.signum() > 0 ? "+" : "") + TradingEngine.rupees(v);
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
