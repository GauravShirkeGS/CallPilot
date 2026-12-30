package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Background tests on every followed call, 1 lot, live prices: own stops 1x and 1.5x the distance to target 1 (never
 * wider than the channel's), PROTECT_THIRD, and the entry tests ENTRY_ACTIVE and ENTRY_CROSS.
 */
class BackgroundTestsTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private Instant now = ZonedDateTime.of(2026, 12, 29, 10, 0, 0, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private final ChannelHandlerTest.MemoryLog log = new ChannelHandlerTest.MemoryLog();
    private TradingEngine engine;
    private ChannelHandler channel;
    private long next = 1;

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    @BeforeEach
    void start() {
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) {}
            public void unwatch(String s) {}
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            public boolean simulated() { return true; }
        };
        Clock clock = new Clock() {
            public ZoneId getZone() { return IST; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
        engine = new TradingEngine(Settings.builder().build(), feed, store, (text, id) -> sent.add(text), clock,
                ChannelHandlerTest.contracts());
        engine.start();
        channel = new ChannelHandler(engine, (text, id) -> sent.add(text), log);
    }

    /** Posts and returns its message id. */
    private long post(String text, Long replyTo) {
        long id = next++;
        channel.onPost(new ChannelPost(id, -100L, id, replyTo, "NEW", text, now));
        return id;
    }

    private TradeCall call(int i) {
        return store.saved.get(i);
    }

    private void price(String symbol, String value) {
        market.put(symbol, bd(value));
        engine.onPrices();
    }

    private Position test(ExitRule rule) {
        return call(0).positions.stream().filter(p -> !p.main && p.rule == rule).findFirst().orElse(null);
    }

    @Test
    void ownStopsAreTheDistanceToTarget1AndNeverWiderThanTheChannels() {
        // Buy 161, target 1 180: 19 away. 1x: 142; 1.5x: 132.50. Channel stop 100.
        assertEquals(0, bd("142").compareTo(ExitRule.OWN_SL_1.startStop(bd("161"), bd("100"), bd("180"))));
        assertEquals(0, bd("132.50").compareTo(ExitRule.OWN_SL_1_5.startStop(bd("161"), bd("100"), bd("180"))));
        // Target 1 far away: the channel's stop is closer, so it is kept.
        assertEquals(0, bd("100").compareTo(ExitRule.OWN_SL_1.startStop(bd("161"), bd("100"), bd("300"))));
        assertEquals(0, bd("100").compareTo(ExitRule.T1.startStop(bd("161"), bd("100"), bd("180"))));

        market.put("S82700", bd("161"));
        post(ChannelFormatsTest.POST_1, null);
        price("S82700", "141");
        assertFalse(test(ExitRule.OWN_SL_1).isOpen());
        assertEquals(0, bd("141").compareTo(test(ExitRule.OWN_SL_1).lastSellPrice));
        assertTrue(test(ExitRule.OWN_SL_1_5).isOpen());
        price("S82700", "132");
        assertFalse(test(ExitRule.OWN_SL_1_5).isOpen());
        assertTrue(call(0).main().isOpen()); // the account keeps the channel's stop
        assertEquals(20, test(ExitRule.OWN_SL_1).quantity);
    }

    @Test
    void protectThirdMovesTheStopToTheBuyPriceAThirdOfTheWay() {
        market.put("S82700", bd("161"));
        post(ChannelFormatsTest.POST_1, null);
        price("S82700", "167"); // a third of the way is 167.34
        assertEquals(0, bd("100").compareTo(test(ExitRule.PROTECT_THIRD).stop));
        price("S82700", "167.50");
        assertEquals(0, bd("161").compareTo(test(ExitRule.PROTECT_THIRD).stop));
        assertEquals(0, bd("100").compareTo(test(ExitRule.PROTECT).stop)); // halfway is 170.50
        price("S82700", "160");
        assertFalse(test(ExitRule.PROTECT_THIRD).isOpen());
        assertEquals("Raised stop", test(ExitRule.PROTECT_THIRD).exitReason);
        assertTrue(test(ExitRule.PROTECT).isOpen());
    }

    @Test
    void entryActiveBuysOnlyAfterActiveWithin30Minutes() {
        market.put("S82700", bd("161"));
        long callPost = post(ChannelFormatsTest.POST_1, null);
        price("S82700", "161.50");
        assertNull(test(ExitRule.ENTRY_ACTIVE)); // no ACTIVE yet
        now = now.plusSeconds(600);
        post("Active 👍", callPost);
        price("S82700", "165"); // above the entry (163.20)
        assertNull(test(ExitRule.ENTRY_ACTIVE));
        now = now.plusSeconds(600);
        price("S82700", "162");
        Position active = test(ExitRule.ENTRY_ACTIVE);
        assertEquals(0, bd("162").compareTo(active.buyPrice));
        assertEquals(0, bd("100").compareTo(active.stop)); // the channel's stop
        price("S82700", "180");
        assertFalse(active.isOpen());
        assertEquals("Target 1", active.exitReason);
    }

    @Test
    void entryActiveGivesUpAfter30Minutes() {
        market.put("S82700", bd("161"));
        long callPost = post(ChannelFormatsTest.POST_1, null);
        post("Active 👍", callPost);
        price("S82700", "165");
        now = now.plusSeconds(31 * 60);
        price("S82700", "162");
        assertNull(test(ExitRule.ENTRY_ACTIVE));
    }

    @Test
    void entryCrossBuysWhenThePriceRisesThroughTheEntry() {
        post(ChannelFormatsTest.POST_1, null); // waiting, entry 160 up to 163.20
        price("S82700", "158");
        assertTrue(call(0).crossBelow);
        price("S82700", "164"); // above the top: neither buys
        assertNull(test(ExitRule.ENTRY_CROSS));
        price("S82700", "162");
        assertEquals(0, bd("162").compareTo(test(ExitRule.ENTRY_CROSS).buyPrice));
    }

    @Test
    void entryCrossNeedsAPriceBelowTheEntryFirst() {
        market.put("S82700", bd("161"));
        post(ChannelFormatsTest.POST_1, null);
        price("S82700", "162");
        price("S82700", "161");
        assertNull(test(ExitRule.ENTRY_CROSS));
        assertFalse(call(0).crossBelow);
    }

    @Test
    void entryCrossKeepsTheChannelsStop() {
        post("Sensex 82700 pe\nBuy - 160 - 165\nTg - 180\nSl 100", null);
        price("S82700", "159");
        price("S82700", "160"); // the main trade and the cross test both buy at 160
        Position cross = test(ExitRule.ENTRY_CROSS);
        assertEquals(0, bd("160").compareTo(cross.buyPrice));
        price("S82700", "99");
        assertFalse(cross.isOpen());
        assertEquals("Stop loss", cross.exitReason);
    }
}
