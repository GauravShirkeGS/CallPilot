package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 2 lots instead of 1 (owner, 28 Dec 2026), display only: totals and biggest fall for all finished account calls and
 * for those where 2 lots pass the ₹2,100 risk limit; calls the ₹15,000 capital could not pay for are marked.
 */
class TwoLotsTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 28);
    private static int minute;

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    /** A finished account call of 1 lot of 65, every position sold at sell. risk: the 1-lot risk the engine saved. */
    private static TradeCall call(String name, String buy, String sell, String risk) {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = name;
        c.tradeDate = DAY;
        c.rule = ExitRule.T1;
        c.riskBudget = bd(risk);
        c.status = TradeCall.Status.CLOSED;
        Instant closed = Instant.parse("2026-12-28T04:00:00Z").plusSeconds(60L * minute++);
        List<BigDecimal> targets = List.of(bd("1000"));
        List<Position> all = new ArrayList<>();
        all.add(Position.open(true, ExitRule.T1, 65, bd(buy), bd("1"), targets, BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, DAY));
        for (ExitRule r : ExitRule.values()) {
            all.add(Position.open(false, r, 65, bd(buy), bd("1"), targets, BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, DAY));
        }
        for (Position p : all) {
            p.sell(65, bd(sell), "Target 1", closed);
        }
        c.positions.addAll(all);
        return c;
    }

    private static void assertMoney(BigDecimal expected, BigDecimal actual) {
        assertEquals(0, expected.compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void chargesAreWorkedOutAgainForTwoLots() {
        TradeCall ce = call("NIFTY 25250 CE", "89.65", "105", "1950");
        Position t1 = ce.positions.get(1);
        BigDecimal expected = bd("1995.50") // (105 - 89.65) x 130
                .subtract(Charges.buy(Charges.Kind.NSE_OPTION, bd("89.65"), 130, DAY))
                .subtract(Charges.sell(Charges.Kind.NSE_OPTION, bd("105"), 130, DAY));
        assertMoney(expected, TwoLots.netWith(t1, 130, DAY));
        // Brokerage is per order, so 2 lots make more than twice 1 lot's result.
        assertTrue(expected.compareTo(t1.net().multiply(BigDecimal.valueOf(2))) > 0);
    }

    @Test
    void thatDaysTradesWouldNotHavePassedTheRiskLimitWithTwoLots() {
        Settings settings = Settings.builder().build();
        TradeCall ce = call("NIFTY 25250 CE", "89.65", "105", "1950");
        TradeCall pe = call("NIFTY 25200 PE", "60.25", "70", "1703");
        TwoLots.Report r = TwoLots.of(List.of(pe, ce), settings);
        assertEquals(List.of(ce, pe), r.calls().stream().map(TwoLots.CallRow::call).toList()); // in the order they closed
        TwoLots.CallRow ceRow = r.calls().get(0);
        assertMoney(bd("3900"), ceRow.risk());
        assertFalse(ceRow.withinRisk());
        assertMoney(bd("11654.50"), ceRow.cost());
        assertTrue(ceRow.affordable());
        assertEquals(2, r.allCalls().get(0).trades());
        assertEquals(0, r.withinRisk().get(0).trades());
        assertEquals(ExitRule.values().length, r.allCalls().size());
    }

    @Test
    void withinRiskOnlyBiggestFallAndUnaffordableCalls() {
        Settings settings = Settings.builder().build();
        TradeCall win = call("A", "60", "70", "900");    // 2 lots risk 1,800: passes
        TradeCall loss = call("B", "60", "50", "1000");  // 2,000: passes
        TradeCall big = call("C", "150", "160", "2000"); // 4,000: over; 150 x 130 = 19,500: more than the capital
        TwoLots.Report r = TwoLots.of(List.of(win, loss, big), settings);
        assertFalse(r.calls().get(2).affordable());
        assertFalse(r.calls().get(2).withinRisk());
        RuleReport.Stats within = r.withinRisk().get(0);
        assertEquals(2, within.trades());
        BigDecimal winNet = r.calls().get(0).netByRule().get(ExitRule.T1);
        BigDecimal lossNet = r.calls().get(1).netByRule().get(ExitRule.T1);
        assertMoney(winNet.add(lossNet), within.net());
        assertMoney(lossNet.negate(), within.biggestFall());
        assertEquals(3, r.allCalls().get(0).trades());
    }

    @Test
    void watchOnlyUnreliableAndOpenCallsAreLeftOut() {
        TradeCall watched = call("W", "60", "70", "900");
        watched.watchOnly = true;
        TradeCall unreliable = call("U", "60", "70", "900");
        unreliable.unreliable = true;
        TradeCall open = call("O", "60", "70", "900");
        open.main().openQuantity = 65;
        assertEquals(List.of(), TwoLots.of(List.of(watched, unreliable, open), Settings.builder().build()).calls());
    }
}
