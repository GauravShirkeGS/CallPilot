package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Details saved with every call, watch-only too (owner, 28 Dec 2026): days to expiry, index, CE/PE, tag, risk and
 * reward to T1, minutes from post to entry, highest and lowest after the buy, index level and its 15-minute move.
 * Unknown values stay null; the index level is never used as an option price.
 */
class CallDetailsTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private Instant now = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private final IndexHistory indexes = new IndexHistory();
    private TradingEngine engine;
    private ChannelHandler channel;
    private long nextEvent = 1;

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
        engine = new TradingEngine(Settings.builder().build(), feed, store, (text, id) -> {}, clock, ChannelHandlerTest.contracts());
        engine.setIndexHistory(indexes);
        engine.start();
        channel = new ChannelHandler(engine, (text, id) -> {}, new ChannelHandlerTest.MemoryLog());
    }

    private TradeCall post(String text) {
        channel.onPost(new ChannelPost(nextEvent, -100L, nextEvent, null, "NEW", text, now));
        nextEvent++;
        return store.saved.get(store.saved.size() - 1);
    }

    private void price(String symbol, String value) {
        market.put(symbol, bd(value));
        engine.onPrices();
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void everyDetailOfAnAccountCall() {
        indexes.record("SENSEX", now.minus(Duration.ofMinutes(15)).minusSeconds(3), bd("82000"));
        indexes.record("SENSEX", now.minusSeconds(4), bd("82110.5"));
        TradeCall c = post(ChannelFormatsTest.POST_1); // Sensex 82700 pe, buy 160 ++, targets 180 / 200, SL 100
        assertEquals(now, c.postedAt);
        assertEquals((int) ChronoUnit.DAYS.between(c.tradeDate, c.contract.expiry()), c.daysToExpiry);
        assertEquals("SENSEX", c.contract.underlying());
        assertEquals(OptionType.PE, c.contract.type());
        assertEquals(Tag.NORMAL, c.tag);
        assertMoney("82110.5", c.indexAtCall);
        assertMoney("110.5", c.indexMove15m);
        assertNull(c.boughtAt);
        assertNull(c.riskToSl); // not bought yet: unknown

        now = now.plusSeconds(90);
        price("S82700", "161");
        assertEquals(now, c.boughtAt);
        assertMoney("1.5", c.minutesToEntry);
        assertMoney("1220", c.riskToSl);  // (161 - 100) x 20
        assertMoney("380", c.rewardToT1); // (180 - 161) x 20
        price("S82700", "170");
        price("S82700", "150");
        assertMoney("170", c.highAfterBuy);
        assertMoney("150", c.lowAfterBuy);
    }

    @Test
    void unknownIndexValuesStayUnknown() {
        TradeCall none = post(ChannelFormatsTest.POST_1);
        assertNull(none.indexAtCall);
        assertNull(none.indexMove15m);
        engine.exit("SENSEX");

        indexes.record("SENSEX", now.minusSeconds(5), bd("82100")); // known now, but nothing from 15 minutes ago
        TradeCall half = post(ChannelFormatsTest.POST_2);
        assertMoney("82100", half.indexAtCall);
        assertNull(half.indexMove15m);
    }

    @Test
    void aStaleIndexLevelIsUnknown() {
        indexes.record("NIFTY", now.minusSeconds(61), bd("25200"));
        assertTrue(indexes.levelAt("NIFTY", now).isEmpty());
        assertTrue(indexes.levelAt("NIFTY", now.minusSeconds(30)).isPresent());
        assertTrue(indexes.levelAt(null, now).isEmpty());
        indexes.record("NIFTY", now.plus(IndexHistory.KEEP).plusSeconds(1), bd("25300"));
        assertTrue(indexes.levelAt("NIFTY", now.minusSeconds(30)).isEmpty()); // older than KEEP: dropped
    }

    @Test
    void watchOnlyCallsGetTheDetailsToo() {
        indexes.record("SENSEX", now.minusSeconds(2), bd("82100"));
        market.put("S82500", bd("126"));
        TradeCall c = post(ChannelFormatsTest.POST_2 + "\nBTST");
        assertTrue(c.watchOnly);
        assertEquals(Tag.BTST, c.tag);
        assertMoney("82100", c.indexAtCall);
        assertEquals(now, c.boughtAt);
        assertMoney("0", c.minutesToEntry);
        assertMoney("720", c.riskToSl);   // (126 - 90) x 20, one lot
        assertMoney("480", c.rewardToT1); // (150 - 126) x 20
    }

    @Test
    void theIndexLevelIsNeverUsedAsTheOptionsPrice() {
        indexes.record("SENSEX", now.minusSeconds(1), bd("161"));
        market.put("INDEX:SENSEX", bd("161"));
        TradeCall c = post(ChannelFormatsTest.POST_1);
        engine.onPrices();
        assertEquals(TradeCall.Status.WAITING, c.status); // no price for the option itself: not bought
        assertNull(c.boughtAt);
    }
}
