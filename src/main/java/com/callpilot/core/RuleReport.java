package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Results of each exit rule after charges, from finished calls in the order they closed. Calls marked UNRELIABLE are
 * never part of it.
 */
public final class RuleReport {
    private RuleReport() {
    }

    /**
     * @param winRate     percent of trades with a result above zero
     * @param averageWin  of the winning trades
     * @param averageLoss of the other trades (zero or below)
     * @param biggestFall the largest drop of the running result from its highest point, as a positive amount
     */
    public record Stats(ExitRule rule, int trades, int wins, BigDecimal net, BigDecimal winRate, BigDecimal averageWin,
                        BigDecimal averageLoss, BigDecimal biggestFall) {}

    /** One line per exit rule, in ExitRule order, from the results that pass the filter. */
    public static List<Stats> of(List<Store.RuleResult> results, Predicate<Store.RuleResult> filter) {
        List<Stats> out = new ArrayList<>();
        for (ExitRule rule : ExitRule.values()) {
            out.add(stats(rule, results.stream().filter(r -> r.rule() == rule && filter.test(r)).toList()));
        }
        return out;
    }

    public static Stats stats(ExitRule rule, List<Store.RuleResult> inOrder) {
        int wins = 0;
        BigDecimal net = BigDecimal.ZERO, won = BigDecimal.ZERO, lost = BigDecimal.ZERO;
        BigDecimal peak = BigDecimal.ZERO, fall = BigDecimal.ZERO;
        for (Store.RuleResult r : inOrder) {
            net = net.add(r.net());
            if (r.net().signum() > 0) {
                wins++;
                won = won.add(r.net());
            } else {
                lost = lost.add(r.net());
            }
            peak = peak.max(net);
            fall = fall.max(peak.subtract(net));
        }
        int trades = inOrder.size();
        int losses = trades - wins;
        return new Stats(rule, trades, wins, net,
                trades == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(wins * 100L).divide(BigDecimal.valueOf(trades), 1, RoundingMode.HALF_UP),
                wins == 0 ? BigDecimal.ZERO : won.divide(BigDecimal.valueOf(wins), 2, RoundingMode.HALF_UP),
                losses == 0 ? BigDecimal.ZERO : lost.divide(BigDecimal.valueOf(losses), 2, RoundingMode.HALF_UP),
                fall);
    }
}
