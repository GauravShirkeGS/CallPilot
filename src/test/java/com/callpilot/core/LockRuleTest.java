package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Exit rule LOCK (owner, 28 Dec 2026), on the NIFTY 25200 PE of that day: 1 lot of 65 bought at 60.25, SL 35,
 * targets 70 / 85 / 100. Target 1 moves the stop to 70, then 77.5 (halfway), 85, 92.5; 100 sells all at exactly 100.
 * Once the stop is at target 1 or higher it sells only when the price is strictly below it.
 */
class LockRuleTest {
    private static final Instant NOW = Instant.parse("2026-12-28T04:30:00Z");

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Position open(String buy, String sl, String... targets) {
        List<BigDecimal> t = new ArrayList<>();
        for (String s : targets) {
            t.add(bd(s));
        }
        return Position.open(false, ExitRule.LOCK, 65, bd(buy), bd(sl), t, BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION,
                LocalDate.of(2026, 12, 28));
    }

    private static Position pe() {
        return open("60.25", "35", "70", "85", "100");
    }

    private static void prices(Position p, String... values) {
        for (String v : values) {
            p.onPrice(bd(v), NOW);
        }
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void atTheLockedStopItStaysOpenAndBelowItSells() {
        Position p = pe();
        prices(p, "70", "70", "70");
        assertTrue(p.isOpen());
        assertMoney("70", p.stop);
        prices(p, "78");
        assertTrue(p.isOpen());
        assertMoney("77.5", p.stop);
        prices(p, "77");
        assertFalse(p.isOpen());
        assertMoney("77", p.lastSellPrice);
        assertEquals("Raised stop", p.exitReason);
        assertMoney("1088.75", p.gross); // (77 - 60.25) x 65
    }

    @Test
    void justBelowTarget1AfterTarget1Sells() {
        Position p = pe();
        prices(p, "70", "69.95");
        assertFalse(p.isOpen());
        assertMoney("69.95", p.lastSellPrice);
    }

    @Test
    void beforeTarget1TheCallsStopLossWorksAtOrBelow() {
        Position p = pe();
        prices(p, "50", "35");
        assertFalse(p.isOpen());
        assertMoney("35", p.lastSellPrice);
        assertEquals("Stop loss", p.exitReason);
    }

    @Test
    void everyStepUpToTheLastTargetWhichSellsAtExactlyThatTarget() {
        Position p = pe();
        assertEquals("Target 1 reached, stop moved to target 1", p.onPrice(bd("70"), NOW));
        assertMoney("70", p.stop);
        assertEquals("Halfway to target 2, stop moved to 77.50", p.onPrice(bd("77.5"), NOW));
        assertMoney("77.5", p.stop);
        assertEquals("Target 2 reached, stop moved to target 2", p.onPrice(bd("85"), NOW));
        assertMoney("85", p.stop);
        assertEquals("Halfway to target 3, stop moved to 92.50", p.onPrice(bd("92.5"), NOW));
        assertMoney("92.5", p.stop);
        assertEquals("Last target reached", p.onPrice(bd("101.5"), NOW));
        assertFalse(p.isOpen());
        assertMoney("100", p.lastSellPrice); // exactly the last target, even when the price jumps past it
        assertEquals("Last target", p.exitReason);
    }

    @Test
    void thatDaysPeWouldHaveSoldNearHalfwayAndTheCeAtTarget1() {
        Position pe = pe();
        prices(pe, "61", "70.5", "80.6", "77.4");
        assertMoney("77.4", pe.lastSellPrice);
        assertMoney("1114.75", pe.gross); // T1 made 633.75 on the same trade

        Position ce = open("89.65", "60", "105", "120");
        prices(ce, "100", "105.05", "106", "104.95");
        assertMoney("104.95", ce.lastSellPrice);
    }

    @Test
    void aJumpBelowTheStopSellsAtTheLivePrice() {
        Position p = pe();
        prices(p, "86", "80");
        assertMoney("80", p.lastSellPrice);
    }

    @Test
    void aCallWithOneTargetSellsAtTarget1() {
        Position p = open("60.25", "35", "70");
        assertEquals("Target 1 reached", p.onPrice(bd("71"), NOW));
        assertMoney("70", p.lastSellPrice);
    }

    @Test
    void afterARestartTheSavedStopAndHighKeepWorking() {
        Position before = pe();
        prices(before, "70", "78");
        // What the database gives back after a restart: the saved stop and highest price, the call's targets.
        Position after = Position.open(false, ExitRule.LOCK, 65, bd("60.25"), bd("35"),
                List.of(bd("70"), bd("85"), bd("100")), BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, LocalDate.of(2026, 12, 28));
        after.id = before.id;
        after.stop = before.stop;
        after.high = before.high;
        prices(after, "77.5");
        assertTrue(after.isOpen());
        prices(after, "77.45");
        assertMoney("77.45", after.lastSellPrice);
    }

    @Test
    void halfwayPointsAreRoundedDownToThePaisa() {
        assertEquals(List.of(bd("70.05"), bd("77.52")), Position.lockLevels(List.of(bd("70.05"), bd("85"))));
    }

    /** Records LOCK's stop and highest price at every save, as the database would see them. */
    static class RecordingStore extends TradingEngineTest.MemoryStore {
        final List<String> lockSaves = new ArrayList<>();

        @Override
        public void save(TradeCall c) {
            super.save(c);
            c.positions.stream().filter(p -> !p.main && p.rule == ExitRule.LOCK)
                    .forEach(p -> lockSaves.add(p.stop.stripTrailingZeros().toPlainString() + "/"
                            + p.high.stripTrailingZeros().toPlainString()));
        }
    }

    @Test
    void theAccountStillSellsAtTarget1AndLocksRaisedStopIsSavedAtOnce() {
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        Instant now = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, ist).toInstant();
        Map<String, BigDecimal> market = new HashMap<>();
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) {}
            public void unwatch(String s) {}
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            public boolean simulated() { return true; }
            public void setPrice(String s, BigDecimal p) { market.put(s, p); }
        };
        RecordingStore store = new RecordingStore();
        TradingEngine engine = new TradingEngine(Settings.builder().build(), feed, store, (text, id) -> {},
                Clock.fixed(now, ist), ChannelHandlerTest.contracts());
        engine.start();
        ChannelHandler channel = new ChannelHandler(engine, (text, id) -> {}, new ChannelHandlerTest.MemoryLog());
        market.put("S82700", bd("161"));
        channel.onPost(new ChannelPost(1, -100L, 1, null, "NEW", ChannelFormatsTest.POST_1, now));
        TradeCall call = store.saved.get(0);
        assertEquals(ExitRule.T1, call.main().rule);
        assertEquals(9, call.positions.size()); // main + T1, STEP, PROTECT, LOCK, SAFE_LOCK and three background tests

        market.put("S82700", bd("180"));
        engine.onPrices();
        assertFalse(call.main().isOpen());
        assertMoney("180", call.main().lastSellPrice);
        market.put("S82700", bd("192"));
        engine.onPrices();
        // The clock has not moved, so this save is the immediate one, not the regular save.
        assertEquals("190/192", store.lockSaves.get(store.lockSaves.size() - 1));
        market.put("S82700", bd("189.95"));
        engine.onPrices();
        Position lock = call.positions.stream().filter(p -> !p.main && p.rule == ExitRule.LOCK).findFirst().orElseThrow();
        assertMoney("189.95", lock.lastSellPrice);
    }
}
