package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Replays on 1-minute candles: approximate, only after the post, the stop first when it shares a minute with a target. */
class CandleReplayTest {
    private static final Command.Buy CALL = ((ChannelPostParser.Result.Call) new ChannelPostParser()
            .parse("Sensex 82600 ce\nBuy - 420 ++\nTg 450 470 ++\nSl 380")).buy();
    private static final Instant POSTED = at(9, 33, 9);
    private static final List<ExitRule> RULES = List.of(ExitRule.T1, ExitRule.OWN_SL_1, ExitRule.LOCK, ExitRule.SAFE_LOCK);

    private static Instant at(int h, int m, int s) {
        return LocalDateTime.of(2026, 12, 30, h, m, s).atZone(CandleReplay.IST).toInstant();
    }

    private static CandleReplay.Candle k(int h, int m, String o, String hi, String lo, String c) {
        return new CandleReplay.Candle(at(h, m, 0), new BigDecimal(o), new BigDecimal(hi), new BigDecimal(lo), new BigDecimal(c));
    }

    private static CandleReplay.Report run(CandleReplay.Candle... candles) {
        return CandleReplay.of("test", CALL, 20, Charges.Kind.BSE_INDEX_OPTION, POSTED, List.of(candles),
                Settings.builder().build(), RULES);
    }

    private static CandleReplay.RuleResult rule(CandleReplay.Report r, ExitRule rule) {
        return r.rules().stream().filter(x -> x.rule() == rule).findFirst().orElseThrow();
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void onlyMinutesAfterThePostAreUsed() {
        // The 09:33 minute holds prices from before the post: never used, even though it was in the window.
        CandleReplay.Report r = run(k(9, 33, "421", "422", "419", "421"), k(9, 34, "440", "445", "435", "440"),
                k(9, 35, "441", "442", "425", "430"));
        assertEquals(at(9, 35, 0), r.boughtAt());
        assertMoney("428.40", r.bought()); // fell into 420 to 428.40 from above
        assertTrue(r.entry().startsWith("available"), r.entry());
    }

    @Test
    void aStopAndATargetInTheSameMinuteCountTheStopFirst() {
        CandleReplay.Report r = run(k(9, 34, "425", "426", "424", "425"), k(9, 35, "425", "455", "370", "440"));
        CandleReplay.RuleResult t1 = rule(r, ExitRule.T1);
        assertMoney("380", t1.sell());
        assertEquals("Stop loss", t1.reason());
        assertMoney("400", rule(r, ExitRule.OWN_SL_1).sell()); // own stop 425 - (450 - 425)
        assertTrue(t1.net().signum() < 0);
    }

    @Test
    void safeLockStepsOnCandlesAndSellsAtTheLastTarget() {
        CandleReplay.Report r = run(k(9, 34, "420", "421", "419", "420"), // bought 420
                k(9, 35, "420", "452", "419", "451"),   // low first (419, above 390), then target 1: stop 450
                k(9, 36, "451", "462", "451", "461"),   // halfway: stop 460
                k(9, 37, "461", "471", "460", "470"));  // low 460 is not below 460; then 470: sell all
        CandleReplay.RuleResult s = rule(r, ExitRule.SAFE_LOCK);
        assertMoney("470", s.sell());
        assertEquals("Last target", s.reason());
        assertMoney("450", rule(r, ExitRule.T1).sell());
        assertTrue(r.targets().get(0).contains("reached in the minute from 09:35"), r.targets().get(0));
        assertTrue(r.targets().get(1).contains("reached in the minute from 09:37"), r.targets().get(1));
    }

    @Test
    void afterTarget1SafeLockSellsJustBelowItsStopInsideAMinute() {
        CandleReplay.Report r = run(k(9, 34, "420", "421", "419", "420"), k(9, 35, "430", "451", "425", "450"),
                k(9, 36, "450", "450", "440", "441"));
        CandleReplay.RuleResult s = rule(r, ExitRule.SAFE_LOCK);
        assertMoney("449.95", s.sell());
    }

    @Test
    void aMinuteThatOpensThroughTheStopSellsAtItsOpen() {
        CandleReplay.Report r = run(k(9, 34, "420", "421", "419", "420"), k(9, 35, "360", "365", "350", "355"));
        assertMoney("360", rule(r, ExitRule.T1).sell());
    }

    @Test
    void theEntryNeverCameOrCameAfterTheStop() {
        CandleReplay.Report never = run(k(9, 34, "440", "448", "435", "440"), k(9, 35, "440", "445", "432", "436"));
        assertNull(never.bought());
        assertTrue(never.entry().startsWith("not available"), never.entry());
        assertTrue(never.rules().isEmpty());
        CandleReplay.Report target = run(k(9, 34, "440", "452", "435", "450"));
        assertTrue(target.entry().contains("target 1"), target.entry());
        List<CandleReplay.Candle> late = new ArrayList<>();
        for (int m = 34; m < 60; m++) {
            late.add(k(9, m, "440", "441", "439", "440"));
        }
        late.add(k(10, 5, "425", "426", "424", "425")); // after 30 minutes
        assertNull(run(late.toArray(new CandleReplay.Candle[0])).bought());
    }

    @Test
    void squareOffAt1510() {
        CandleReplay.Report r = run(k(9, 34, "420", "421", "419", "420"), k(15, 9, "425", "426", "424", "425"),
                k(15, 10, "426", "427", "425", "426"));
        assertEquals("Square-off 15:10", rule(r, ExitRule.T1).reason());
        assertMoney("426", rule(r, ExitRule.T1).sell());
    }
}
