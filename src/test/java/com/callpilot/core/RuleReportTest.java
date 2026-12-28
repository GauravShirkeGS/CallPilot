package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class RuleReportTest {
    private static Store.RuleResult r(ExitRule rule, String net, boolean watch, Tag tag) {
        return new Store.RuleResult(rule, new BigDecimal(net), watch, tag, null);
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void netWinRateAveragesAndBiggestFall() {
        // Running result: +400, +100, -500, -200, +700. Highest +400, lowest after it -500: a fall of 900.
        List<Store.RuleResult> results = List.of(r(ExitRule.T1, "400", false, Tag.NORMAL),
                r(ExitRule.T1, "-300", false, Tag.NORMAL), r(ExitRule.T1, "-600", false, Tag.RISKY),
                r(ExitRule.T1, "300", false, Tag.NORMAL), r(ExitRule.T1, "900", false, Tag.NORMAL));
        RuleReport.Stats s = RuleReport.stats(ExitRule.T1, results);
        assertEquals(5, s.trades());
        assertEquals(3, s.wins());
        assertMoney("700", s.net());
        assertMoney("60.0", s.winRate());
        assertMoney("533.33", s.averageWin());
        assertMoney("-450", s.averageLoss());
        assertMoney("900", s.biggestFall());
    }

    @Test
    void aFallFromTheStartCountsFromZero() {
        RuleReport.Stats s = RuleReport.stats(ExitRule.STEP,
                List.of(r(ExitRule.STEP, "-100", false, Tag.NORMAL), r(ExitRule.STEP, "-50", false, Tag.NORMAL)));
        assertMoney("150", s.biggestFall());
        assertMoney("0", s.winRate());
        assertMoney("0", s.averageWin());
    }

    @Test
    void oneLinePerRuleAndTheFilterSplitsAccountFromAllCalls() {
        List<Store.RuleResult> results = List.of(r(ExitRule.T1, "400", false, Tag.NORMAL),
                r(ExitRule.T1, "-200", true, Tag.BTST), r(ExitRule.PROTECT, "0", false, Tag.NORMAL));
        List<RuleReport.Stats> account = RuleReport.of(results, x -> !x.watchOnly());
        List<RuleReport.Stats> all = RuleReport.of(results, x -> true);
        assertEquals(List.of(ExitRule.T1, ExitRule.STEP, ExitRule.PROTECT, ExitRule.LOCK), account.stream().map(RuleReport.Stats::rule).toList());
        assertMoney("400", account.get(0).net());
        assertMoney("200", all.get(0).net());
        assertEquals(0, account.get(1).trades());
        assertEquals(1, account.get(2).trades());
    }
}
