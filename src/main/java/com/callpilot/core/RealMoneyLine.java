package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * "Real money rules" (owner, 29 Dec 2026), display only: the same calls the paper account follows from the rules
 * change, replayed from 15,000 with the rules for real money: 1 lot, at most 2,100 risk a trade, at most 2,100 loss a
 * day, at most 3 trades a day, 1 open trade, and a stop for good when the balance falls to 10,500. Each trade sells at
 * the prices of the main rule's 1-lot background position (live prices only). Sends nothing.
 */
public final class RealMoneyLine {
    public static final BigDecimal START = new BigDecimal("15000");
    public static final BigDecimal MAX_RISK = new BigDecimal("2100");
    public static final BigDecimal MAX_DAILY_LOSS = new BigDecimal("2100");
    public static final int MAX_PER_DAY = 3;
    public static final BigDecimal STOP_AT = new BigDecimal("10500");

    /** One call: taken (with its result) or skipped (with the reason). */
    public record Row(TradeCall call, boolean taken, BigDecimal net, String why) {}

    public record Result(List<Row> rows, int trades, BigDecimal total, BigDecimal balance, BigDecimal biggestFall,
                         LocalDate stoppedOn, int unreliableLeftOut) {}

    private RealMoneyLine() {
    }

    /** finished: finished option calls (account and watch-only); only those traded from from are used. */
    public static Result of(List<TradeCall> finished, Settings settings, LocalDate from) {
        List<TradeCall> usable = finished.stream()
                .filter(c -> c.isOption() && from != null && !c.tradeDate.isBefore(from) && closed(c, settings) != null)
                .toList();
        int unreliable = (int) usable.stream().filter(c -> c.unreliable).count();
        List<TradeCall> calls = usable.stream().filter(c -> !c.unreliable)
                .sorted(Comparator.comparing(RealMoneyLine::boughtAt)).toList();
        List<Row> rows = new ArrayList<>();
        BigDecimal balance = START;
        BigDecimal peak = START;
        BigDecimal fall = BigDecimal.ZERO;
        LocalDate stopped = null;
        LocalDate day = null;
        int today = 0;
        BigDecimal realisedToday = BigDecimal.ZERO;
        Instant openUntil = null;
        int trades = 0;
        for (TradeCall c : calls) {
            Position p = closed(c, settings);
            if (!c.tradeDate.equals(day)) {
                day = c.tradeDate;
                today = 0;
                realisedToday = BigDecimal.ZERO;
            }
            BigDecimal riskPerLot = riskPerLot(c, settings);
            BigDecimal cost = p.buyPrice.multiply(BigDecimal.valueOf(p.lotSize));
            BigDecimal purse = START.min(balance);
            String why = null;
            if (stopped != null) {
                why = "stopped on " + stopped + " (balance fell to " + TradingEngine.rupees(STOP_AT) + ")";
            } else if (openUntil != null && openUntil.isAfter(boughtAt(c))) {
                why = "a trade was still open";
            } else if (today >= MAX_PER_DAY) {
                why = "3 trades already that day";
            } else if (riskPerLot.compareTo(MAX_RISK) > 0) {
                why = "1 lot risks " + TradingEngine.rupees(riskPerLot) + ", over " + TradingEngine.rupees(MAX_RISK);
            } else if (riskPerLot.compareTo(MAX_DAILY_LOSS.add(realisedToday)) > 0) {
                why = "only " + TradingEngine.rupees(MAX_DAILY_LOSS.add(realisedToday).max(BigDecimal.ZERO))
                        + " left of that day's loss limit";
            } else if (cost.compareTo(purse) > 0) {
                why = "1 lot costs " + TradingEngine.rupees(cost) + ", the purse had " + TradingEngine.rupees(purse);
            }
            if (why != null) {
                rows.add(new Row(c, false, BigDecimal.ZERO, why));
                continue;
            }
            BigDecimal net = LotComparison.netWith(p, p.lotSize, c.tradeDate);
            trades++;
            today++;
            realisedToday = realisedToday.add(net);
            openUntil = p.closedAt;
            balance = balance.add(net);
            peak = peak.max(balance);
            fall = fall.max(peak.subtract(balance));
            if (balance.compareTo(STOP_AT) <= 0) {
                stopped = c.tradeDate;
            }
            rows.add(new Row(c, true, net, null));
        }
        return new Result(rows, trades, balance.subtract(START), balance, fall, stopped, unreliable);
    }

    /** The main rule's 1-lot background position, if it has closed. */
    private static Position closed(TradeCall c, Settings settings) {
        Position p = c.positions.stream().filter(x -> !x.main && x.rule == settings.mainRule()).findFirst().orElse(null);
        return p == null || p.isOpen() ? null : p;
    }

    private static Instant boughtAt(TradeCall c) {
        return c.boughtAt != null ? c.boughtAt : c.createdAt;
    }

    /** 1 lot's risk from the top of the whole entry (a range, or "++" up to aboveMaxPercent) to the stop loss. */
    static BigDecimal riskPerLot(TradeCall c, Settings settings) {
        BigDecimal from = c.entryHigh != null ? c.entryHigh
                : c.entryAbove ? c.entry.add(c.entry.multiply(settings.aboveMaxPercent())
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP))
                : c.entry;
        return from.subtract(c.stopLoss).multiply(BigDecimal.valueOf(c.lotSize()));
    }
}
