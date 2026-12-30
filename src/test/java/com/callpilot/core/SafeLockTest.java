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
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * SAFE_LOCK (owner, 30 Dec 2026), with the owner's example: buy 420, targets 450 / 470, channel stop 380. Start stop
 * 390; a third of the way (430) to the buy price; target 1 (450) no sale, stop 450; halfway (460) stop 460; last target
 * (470) sell all. Before target 1 at or below the stop sells; after it only strictly below; always at the live price.
 */
class SafeLockTest {
    private static final Instant T = Instant.parse("2026-12-30T04:00:00Z");

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Position open(String buy, String channelStop, String... targets) {
        List<BigDecimal> t = Arrays.stream(targets).map(BigDecimal::new).toList();
        BigDecimal stop = ExitRule.SAFE_LOCK.startStop(bd(buy), bd(channelStop), t.get(0));
        return Position.open(false, ExitRule.SAFE_LOCK, 20, bd(buy), stop, t, BigDecimal.ZERO, 20, Charges.Kind.BSE_OPTION,
                LocalDate.of(2026, 12, 30));
    }

    private static void prices(Position p, String... prices) {
        for (String s : prices) {
            p.onPrice(bd(s), T);
        }
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void theOwnersExampleStepByStep() {
        Position p = open("420", "380", "450", "470");
        assertMoney("390", p.stop); // 420 - (450 - 420)
        prices(p, "429.95");
        assertMoney("390", p.stop);
        assertEquals("A third of the way to target 1, stop moved to the buy price", p.onPrice(bd("430"), T));
        assertMoney("420", p.stop);
        assertEquals("Target 1 reached, stop moved to target 1", p.onPrice(bd("450"), T));
        assertTrue(p.isOpen(), "no sale at target 1");
        assertMoney("450", p.stop);
        prices(p, "450", "450");
        assertTrue(p.isOpen(), "at the stop after target 1: not sold");
        prices(p, "460");
        assertMoney("460", p.stop);
        prices(p, "470");
        assertFalse(p.isOpen());
        assertMoney("470", p.lastSellPrice);
        assertEquals("Last target", p.exitReason);
    }

    @Test
    void theStartStopIsNeverFurtherThanTheChannels() {
        assertMoney("400", ExitRule.SAFE_LOCK.startStop(bd("420"), bd("400"), bd("450")));
        assertMoney("390", ExitRule.SAFE_LOCK.startStop(bd("420"), bd("380"), bd("450")));
    }

    @Test
    void beforeTarget1AtTheStopSells() {
        Position p = open("420", "380", "450", "470");
        prices(p, "400", "390");
        assertFalse(p.isOpen());
        assertMoney("390", p.lastSellPrice);
        assertEquals("Stop loss", p.exitReason);
    }

    @Test
    void afterTarget1OnlyStrictlyBelowSellsAtTheLivePrice() {
        Position p = open("420", "380", "450", "470");
        prices(p, "450", "450", "449.95");
        assertFalse(p.isOpen());
        assertMoney("449.95", p.lastSellPrice);
        Position q = open("420", "380", "450", "470");
        prices(q, "461", "459.95");
        assertMoney("459.95", q.lastSellPrice);
    }

    @Test
    void oneTargetSellsThere() {
        Position p = open("420", "380", "450");
        prices(p, "435", "450");
        assertFalse(p.isOpen());
        assertMoney("450", p.lastSellPrice);
        assertEquals("Target 1", p.exitReason);
    }

    @Test
    void threeTargetsStepEveryHalfway() {
        Position p = open("420", "380", "450", "470", "500");
        prices(p, "450");
        assertMoney("450", p.stop);
        prices(p, "460");
        assertMoney("460", p.stop);
        prices(p, "470");
        assertMoney("470", p.stop);
        assertTrue(p.isOpen());
        prices(p, "485");
        assertMoney("485", p.stop);
        prices(p, "500");
        assertFalse(p.isOpen());
        assertMoney("500", p.lastSellPrice);
    }

    @Test
    void aJumpThroughTheStopSellsAtTheRealPrice() {
        Position p = open("420", "380", "450", "470");
        prices(p, "431"); // stop 420
        prices(p, "401");
        assertFalse(p.isOpen());
        assertMoney("401", p.lastSellPrice);
        assertEquals("Raised stop", p.exitReason);
        Position q = open("420", "380", "450", "470");
        prices(q, "462", "440"); // stop 460, jumps to 440
        assertMoney("440", q.lastSellPrice);
    }

    @Test
    void theStopNeverGoesDown() {
        Position p = open("420", "380", "450", "470", "500");
        BigDecimal before = p.stop;
        for (String s : new String[] {"425", "431", "426", "445", "452", "451", "458", "461", "455", "468", "463", "472"}) {
            p.onPrice(bd(s), T);
            if (!p.isOpen()) {
                break;
            }
            assertTrue(p.stop.compareTo(before) >= 0, "stop went down at " + s);
            before = p.stop;
        }
    }

    @Test
    void aRestartInTheMiddleKeepsTheStopAndTheSteps() {
        Position p = open("420", "380", "450", "470", "500");
        prices(p, "455"); // stop 450
        // As loaded back from the database: the saved stop and highest price.
        Position back = Position.open(false, ExitRule.SAFE_LOCK, 20, p.buyPrice, p.initialStop, p.targets, BigDecimal.ZERO,
                20, Charges.Kind.BSE_OPTION, LocalDate.of(2026, 12, 30));
        back.stop = p.stop;
        back.high = p.high;
        prices(back, "452");
        assertMoney("450", back.stop);
        assertTrue(back.isOpen(), "after target 1 the restarted trade still sells only strictly below");
        prices(back, "460");
        assertMoney("460", back.stop);
        prices(back, "459.95");
        assertMoney("459.95", back.lastSellPrice);
    }

    // ---- The account switch (prepared, off until the owner approves) ------------------------------

    private Instant now = ZonedDateTime.of(2026, 12, 31, 9, 47, 8, 0, ZoneId.of("Asia/Kolkata")).toInstant();

    private TradingEngine engine(Map<String, BigDecimal> market, List<String> sent, TradingEngineTest.MemoryStore store) {
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) {}
            public void unwatch(String s) {}
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            public boolean simulated() { return true; }
        };
        Clock clock = new Clock() {
            public ZoneId getZone() { return ist; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
        ContractList contracts = new ContractList(LocalDate.of(2026, 12, 31), List.of(new Contract("SENSEX", bd("83100"),
                OptionType.CE, LocalDate.of(2027, 1, 7), 20, "BFO", "S83100", "S83100")));
        TradingEngine e = new TradingEngine(PaperRulesTest.paperRules(), feed, store, (text, id) -> sent.add(text), clock, contracts);
        return e;
    }

    private static Command.Buy call() {
        return ((ChannelPostParser.Result.Call) new ChannelPostParser().parse(RepeatCallTest.FIRST)).buy();
    }

    @Test
    void untilTheDateIsSetTheAccountStaysOnT1() {
        Map<String, BigDecimal> market = new HashMap<>(Map.of("S83100", bd("212")));
        TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
        TradingEngine e = engine(market, new ArrayList<>(), store);
        e.setMainRuleFrom(ExitRule.SAFE_LOCK, null);
        e.start();
        e.accept(call(), "test", now);
        assertEquals(ExitRule.T1, store.saved.get(0).main().rule);
        assertTrue(store.saved.get(0).positions.stream().anyMatch(p -> !p.main && p.rule == ExitRule.SAFE_LOCK),
                "SAFE_LOCK runs in the background");
    }

    @Test
    void fromTheDateTheAccountUsesSafeLockWithLotsFromTheChannelsStop() {
        Map<String, BigDecimal> market = new HashMap<>(Map.of("S83100", bd("212")));
        List<String> sent = new ArrayList<>();
        TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
        TradingEngine e = engine(market, sent, store);
        e.setMainRuleFrom(ExitRule.SAFE_LOCK, LocalDate.of(2026, 12, 31));
        e.start();
        e.accept(call(), "test", now);
        TradeCall c = store.saved.get(0);
        assertEquals(ExitRule.SAFE_LOCK, c.main().rule);
        assertEquals(40, c.main().quantity, "2 lots: risk from the channel's stop 160, not our 194");
        assertMoney("194", c.main().stop); // 212 - (230 - 212)
        assertTrue(c.positions.stream().anyMatch(p -> !p.main && p.rule == ExitRule.T1), "T1 runs in the background");
        String buy = sent.stream().filter(s -> s.startsWith("PAPER BUY")).findFirst().orElseThrow();
        assertTrue(buy.contains("Our stop ₹194.00 (channel's stop ₹160.00), targets ₹230.00 / ₹250.00 / ₹270.00"), buy);

        market.put("S83100", bd("218"));
        e.onPrices();
        assertTrue(sent.get(sent.size() - 1).contains("A third of the way to target 1, stop moved to the buy price. Stop loss ₹212.00"),
                sent.get(sent.size() - 1));
        market.put("S83100", bd("231"));
        e.onPrices();
        assertTrue(c.main().isOpen(), "no sale at target 1");
        assertTrue(sent.get(sent.size() - 1).contains("stop moved to target 1. Stop loss ₹230.00"), sent.get(sent.size() - 1));
    }
}
