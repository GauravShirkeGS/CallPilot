package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TradingEngineTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String CALL = "BUY TATASTEEL\nENTRY 150\nSL 146\nTARGET 158";

    /** A Monday at 10:00. */
    private Instant now = ZonedDateTime.of(2026, 12, 21, 10, 0, 0, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final MemoryStore store = new MemoryStore();
    private TradingEngine engine;
    private CommandHandler handler;

    @BeforeEach
    void setUp() {
        restart();
        market.put("TATASTEEL", new BigDecimal("150"));
    }

    private void restart() {
        // Stock tests: a fixed 125 shares a trade, risk 500 a trade and 1,500 a day, 3 trades a day.
        Settings settings = Settings.builder().capital(bd("1000000")).floor(BigDecimal.ZERO).lotsPerTrade(125)
                .maxOpenTrades(0).maxTradesPerDay(3).maxRiskPerTrade(bd("500")).maxDailyLoss(bd("1500"))
                .tradeStocks(true).enforceMarketHours(true).holidays(Set.of(LocalDate.of(2026, 12, 25))).build();
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) {}
            public void unwatch(String s) {}
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            // Prices set by hand, like simulated ones. Live mode has its own test (LivePriceEngineTest).
            public boolean simulated() { return true; }
        };
        Clock clock = new Clock() {
            public ZoneId getZone() { return IST; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
        engine = new TradingEngine(settings, feed, store, (text, id) -> sent.add(text), clock);
        engine.start();
        handler = new CommandHandler(engine);
    }

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private String say(String text) {
        return handler.handle(text, now);
    }

    private void price(String... values) {
        for (String v : values) {
            market.put("TATASTEEL", bd(v));
            engine.onPrices();
        }
    }

    private TradeCall call() {
        return store.saved.get(store.saved.size() - 1);
    }

    private BigDecimal gross(ExitRule rule) {
        return call().positions.stream().filter(p -> !p.main && p.rule == rule).findFirst().orElseThrow().gross;
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void quantityComesFromTheRiskLimit() {
        assertEquals("Accepted.", say(CALL));
        assertEquals(125, call().main().quantity);
        assertEquals(9, call().positions.size()); // the main trade and one per exit rule (not the entry tests)
    }

    @Test
    void chargesMatchTheWorkedExample() {
        // Angel One: buy ₹18,750: brokerage 18.75 (0.1%), exchange 0.58, SEBI 0.02, GST 3.48, stamp 0.56 = 23.39
        // sell ₹19,750: brokerage 19.75, exchange 0.61, SEBI 0.02, GST 3.67, STT 4.94 = 28.98
        assertEquals(bd("23.39"), Charges.buy(bd("150"), 125));
        assertEquals(bd("28.98"), Charges.sell(bd("158"), 125));
    }

    @Test
    void straightFallLosesTheRiskAmountOnEveryRule() {
        say(CALL);
        price("148", "146");
        // The channel's stop on every rule that uses it (the own stops are closer; the entry tests did not buy).
        for (ExitRule r : List.of(ExitRule.T1, ExitRule.STEP, ExitRule.PROTECT, ExitRule.LOCK, ExitRule.PROTECT_THIRD)) {
            assertMoney("-500", gross(r));
        }
        assertEquals(TradeCall.Status.CLOSED, call().status);
    }

    @Test
    void gapThroughTheStopFillsAtTheWorsePrice() {
        say(CALL);
        price("140");
        assertMoney("-1250", call().main().gross);
    }

    @Test
    void protectMovesItsStopToTheBuyPriceHalfwayToTarget1() {
        say(CALL);
        price("154", "150"); // halfway to 158 is 154
        assertMoney("0", gross(ExitRule.PROTECT));
        assertTrue(call().main().isOpen(), "T1 has no halfway stop");
        price("146");
        assertMoney("-500", gross(ExitRule.T1));
        assertMoney("-500", gross(ExitRule.STEP));
        assertMoney("-500", call().main().gross);
    }

    @Test
    void theMainRuleSellsEverythingAtTarget1() {
        say(CALL);
        price("158");
        assertMoney("1000", call().main().gross);
        assertFalse(call().main().isOpen());
        assertEquals("Target 1", call().main().exitReason);
        assertMoney("1000", gross(ExitRule.T1));
        assertMoney("1000", gross(ExitRule.PROTECT));
        assertMoney("1000", gross(ExitRule.STEP)); // one target: it is also the last
        assertTrue(sent.stream().anyMatch(s -> s.startsWith("PAPER SELL TATASTEEL at ₹158.00")), sent.toString());
    }

    @Test
    void stepRaisesTheStopEachTargetAndSellsAtTheLast() {
        ChannelHandler channel = new ChannelHandler(engine, (text, id) -> sent.add(text));
        market.put("TATASTEEL", bd("150.10"));
        channel.onPost("NEW", "BUY TATASTEEL ABOVE 150 SL 146.5 TGT 158/165/172", now);
        assertEquals(List.of(bd("158"), bd("165"), bd("172")), call().main().targets);
        price("158");
        assertFalse(call().main().isOpen()); // the main rule sells all at target 1
        assertMoney("987.50", call().main().gross); // (158 - 150.10) x 125
        Position step = call().positions.stream().filter(p -> !p.main && p.rule == ExitRule.STEP).findFirst().orElseThrow();
        assertMoney("150.10", step.stop); // target 1: stop to the buy price
        price("165");
        assertMoney("158", step.stop); // target 2: stop to target 1
        price("172");
        assertFalse(step.isOpen());
        assertEquals("Last target", step.exitReason);
        assertMoney("2737.50", step.gross); // (172 - 150.10) x 125
    }

    @Test
    void stepFallingBackAfterTarget2SellsAtTarget1() {
        ChannelHandler channel = new ChannelHandler(engine, (text, id) -> sent.add(text));
        market.put("TATASTEEL", bd("150.10"));
        channel.onPost("NEW", "BUY TATASTEEL ABOVE 150 SL 146.5 TGT 158/165/172", now);
        price("158", "165", "160", "157");
        assertMoney("862.50", gross(ExitRule.STEP)); // sold at 157, the first price at or below the stop of 158
        assertEquals("Raised stop", call().positions.stream().filter(p -> p.rule == ExitRule.STEP && !p.main)
                .findFirst().orElseThrow().exitReason);
    }

    @Test
    void manualExitLeavesTheComparisonRulesRunning() {
        say(CALL);
        price("153");
        say("EXIT TATASTEEL");
        assertMoney("375", call().main().gross);
        price("158");
        assertMoney("1000", gross(ExitRule.T1));
        assertMoney("375", call().main().gross);
    }

    @Test
    void sellHalfThenTarget1SellsTheRest() {
        say(CALL);
        price("153");
        say("HALF TATASTEEL");
        assertEquals(63, call().main().openQuantity);
        price("158");
        assertFalse(call().main().isOpen());
        assertMoney("690", call().main().gross); // 62 x 3 by hand + 63 x 8 at target 1
    }

    @Test
    void waitsWhenThePriceIsFarAndExpires() {
        market.put("TATASTEEL", bd("152"));
        assertTrue(say(CALL).contains("Waiting"));
        assertNull(call().main());
        now = now.plusSeconds(30 * 60);
        price("150");
        assertEquals(TradeCall.Status.CANCELLED, call().status);
    }

    @Test
    void waitsForBreakoutFromBelow() {
        market.put("TATASTEEL", bd("148"));
        say(CALL);
        assertNull(call().main());
        price("149.80");
        assertEquals(TradeCall.Status.OPEN, call().status);
        assertEquals(125, call().main().quantity);
    }

    @Test
    void channelCallAboveNeverFillsBelowEntry() {
        ChannelHandler channel = new ChannelHandler(engine, (text, id) -> sent.add(text));
        market.put("TATASTEEL", bd("149.90"));
        // ABOVE counts risk from the top of the entry (150.45): 125 x 3.95 = 493.75, inside the 500 limit.
        channel.onPost("NEW", "BUY TATASTEEL ABOVE 150 SL 146.5 TGT 158/165", now);
        assertFalse(call().watchOnly);
        assertNull(call().main());
        price("150.10");
        assertMoney("150.10", call().main().buyPrice);
        channel.onPost("EDIT", "BUY TATASTEEL ABOVE 150 SL 147 TGT 158/165", now);
        assertMoney("146.5", call().main().stop);
        // Updates from the channel are never traded: "book half" and "exit" posts change nothing.
        channel.onPost("NEW", "TATASTEEL book half", now);
        channel.onPost("NEW", "EXIT TATASTEEL", now);
        assertEquals(call().main().quantity, call().main().openQuantity);
        assertEquals(TradeCall.Status.OPEN, call().status);
        engine.exit("TATASTEEL");
        channel.onPost("NEW", "BUY TATASTEEL ABOVE 150 SL 146 TGT 158", now.minusSeconds(61));
        assertTrue(sent.get(sent.size() - 1).contains("too old"));
    }

    @Test
    void notBoughtAtOrBelowTheStop() {
        market.put("TATASTEEL", bd("146"));
        assertTrue(say(CALL).contains("not bought"));
        assertEquals(TradeCall.Status.CANCELLED, call().status);
    }

    @Test
    void dailyLossIncludesOpenRiskAndCharges() {
        for (String s : List.of("AAA", "BBB", "CCC", "DDD")) {
            market.put(s, bd("150"));
        }
        say(CALL.replace("TATASTEEL", "AAA"));
        market.put("AAA", bd("146"));
        engine.onPrices();
        say(CALL.replace("TATASTEEL", "BBB"));
        say(CALL.replace("TATASTEEL", "CCC"));
        // Limit left: 1500 - 550 (loss with Angel One charges) - 523 (open risk + buy charges) = 426. The fixed 125
        // shares risk 500, so the third call is not traded: it is followed as watch only, with 1 share.
        assertTrue(call().watchOnly);
        assertTrue(call().watchReason.contains("left of today's loss limit"), call().watchReason);
        assertEquals(1, call().main().quantity);
    }

    @Test
    void lossLimitBlocksAfterABigGap() {
        say(CALL);
        price("130");
        market.put("BBB", bd("150"));
        String reply = say(CALL.replace("TATASTEEL", "BBB"));
        assertTrue(reply.startsWith("WATCH ONLY") && reply.contains("left of today's loss limit"), reply);
    }

    @Test
    void duplicateOldAndOutOfHoursCallsAreRefused() {
        say(CALL);
        assertTrue(say(CALL).contains("already an active trade"));
        assertTrue(handler.handle(CALL.replace("TATASTEEL", "BBB"), now.minusSeconds(61)).contains("too old"));
        now = ZonedDateTime.of(2026, 12, 21, 15, 0, 0, 0, IST).toInstant();
        assertTrue(say(CALL.replace("TATASTEEL", "BBB")).contains("only taken on market days"));
        now = ZonedDateTime.of(2026, 12, 25, 11, 0, 0, 0, IST).toInstant();
        assertTrue(say(CALL.replace("TATASTEEL", "BBB")).contains("only taken on market days"));
    }

    @Test
    void stopOnlyMovesUpAndNotAbovePrice() {
        say(CALL);
        price("152");
        assertTrue(say("SL 145").contains("only move up"));
        assertTrue(say("SL 153").contains("above the current price"));
        assertTrue(say("SL 149").contains("149.00"));
        price("149");
        assertMoney("-125", call().main().gross);
        assertTrue(call().positions.stream().anyMatch(p -> !p.main && p.rule == ExitRule.T1 && p.isOpen()));
    }

    @Test
    void squareOffClosesEverything() {
        say(CALL);
        now = ZonedDateTime.of(2026, 12, 21, 15, 10, 0, 0, IST).toInstant();
        price("151");
        assertFalse(call().needsPrices());
        assertMoney("125", call().main().gross);
    }

    @Test
    void stopAllClosesBlocksAndSurvivesRestart() {
        say(CALL);
        assertTrue(say("STOP ALL").contains("Closed 1"));
        restart();
        assertTrue(say(CALL).contains("blocked by STOP ALL")); // followed as watch only
        say("RESUME");
        assertEquals("Accepted.", say(CALL)); // the watched copy does not block the account
    }

    @Test
    void openTradeSurvivesRestart() {
        say(CALL);
        price("155");
        say("SL 149");
        restart();
        price("149");
        assertFalse(call().main().isOpen());
        assertMoney("-125", call().main().gross); // the raised stop was kept
    }

    @Test
    void buyFillsWithinMilliseconds() {
        long start = System.nanoTime();
        say(CALL);
        assertTrue(System.nanoTime() - start < 200_000_000L);
        assertEquals(TradeCall.Status.OPEN, call().status);
    }

    static class MemoryStore implements Store {
        final List<TradeCall> saved = new ArrayList<>();
        boolean stopped;
        boolean paused;
        /** The account's result of earlier days, as the database would sum it. */
        BigDecimal pastResult = BigDecimal.ZERO;

        public void save(TradeCall c) { if (!saved.contains(c)) saved.add(c); }
        public List<TradeCall> loadCurrent(LocalDate today) { return List.copyOf(saved); }
        public boolean isStopped() { return stopped; }
        public void setStopped(boolean s) { stopped = s; }
        public boolean isPaused() { return paused; }
        public void setPaused(boolean p) { paused = p; }
        public BigDecimal accountResultBefore(LocalDate day) { return pastResult; }
        public List<RuleResult> ruleResults() { return List.of(); }
    }
}
