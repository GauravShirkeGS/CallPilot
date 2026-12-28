package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * What the account's finished trades would have made with 2 lots instead of 1 (owner, 28 Dec 2026). Display only:
 * the account always trades its configured lots. Charges are worked out again for 2 lots, so they are not simply
 * doubled. Each call says whether 2 lots would have passed the per-trade risk limit and whether the capital could
 * have paid for them.
 */
public final class TwoLots {
    public static final int LOTS = 2;

    /** One finished account call. netByRule: its result with 2 lots under each exit rule, after charges. */
    public record CallRow(TradeCall call, BigDecimal cost, BigDecimal risk, boolean withinRisk, boolean affordable,
                          Map<ExitRule, BigDecimal> netByRule) {}

    /** allCalls and withinRisk: one line per exit rule. */
    public record Report(List<CallRow> calls, List<RuleReport.Stats> allCalls, List<RuleReport.Stats> withinRisk) {}

    private TwoLots() {
    }

    /** calls: the account's finished calls (not watch-only, not UNRELIABLE), in any order. */
    public static Report of(List<TradeCall> calls, Settings settings) {
        List<CallRow> rows = new ArrayList<>();
        List<TradeCall> ordered = calls.stream().filter(c -> !c.watchOnly && !c.unreliable && c.main() != null
                        && !c.main().isOpen())
                .sorted(Comparator.comparing(c -> c.main().closedAt, Comparator.nullsLast(Comparator.naturalOrder()))).toList();
        for (TradeCall c : ordered) {
            Position m = c.main();
            int lots = Math.max(1, m.quantity / m.lotSize);
            int qty = LOTS * m.lotSize;
            BigDecimal risk = c.riskBudget.divide(BigDecimal.valueOf(lots), 2, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(LOTS));
            BigDecimal cost = m.buyPrice.multiply(BigDecimal.valueOf(qty));
            Map<ExitRule, BigDecimal> net = new EnumMap<>(ExitRule.class);
            for (Position p : c.positions) {
                if (!p.main && !p.isOpen()) {
                    net.put(p.rule, netWith(p, qty, c.tradeDate));
                }
            }
            rows.add(new CallRow(c, cost, risk, risk.compareTo(settings.maxRiskPerTrade()) <= 0,
                    cost.compareTo(settings.capital()) <= 0, net));
        }
        return new Report(rows, stats(rows, false), stats(rows, true));
    }

    /** A closed position's result with qty instead of its own quantity: same prices, charges worked out again. */
    static BigDecimal netWith(Position p, int qty, LocalDate day) {
        BigDecimal sold = p.buyPrice.add(p.gross.divide(BigDecimal.valueOf(p.quantity), 4, RoundingMode.HALF_UP));
        LocalDate sellDay = p.closedAt == null ? day : LocalDate.ofInstant(p.closedAt, Charges.IST);
        BigDecimal gross = sold.subtract(p.buyPrice).multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);
        BigDecimal charges = Charges.buy(p.chargeKind, p.buyPrice, qty, day)
                .add(Charges.sell(p.chargeKind, sold.setScale(2, RoundingMode.HALF_UP), qty, sellDay));
        return gross.subtract(charges);
    }

    private static List<RuleReport.Stats> stats(List<CallRow> rows, boolean onlyWithinRisk) {
        List<RuleReport.Stats> out = new ArrayList<>();
        for (ExitRule rule : ExitRule.values()) {
            List<Store.RuleResult> results = rows.stream().filter(r -> !onlyWithinRisk || r.withinRisk())
                    .filter(r -> r.netByRule().containsKey(rule))
                    .map(r -> new Store.RuleResult(rule, r.netByRule().get(rule))).toList();
            out.add(RuleReport.stats(rule, results));
        }
        return out;
    }
}
