package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The price tape (28 Dec 2026): every bought call's live prices, from the buy until square-off (15:10), with times,
 * repeats skipped, even after all its positions have closed. Account and watch-only calls alike.
 */
class PriceTapeTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private Instant now = at(10, 0);
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final Set<String> watched = new HashSet<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private final List<String> tape = new ArrayList<>();
    private final List<UUID> tapedCalls = new ArrayList<>();
    private TradingEngine engine;
    private ChannelHandler channel;
    private long nextEvent = 1;

    private static Instant at(int h, int m) {
        return ZonedDateTime.of(2026, 12, 28, h, m, 0, 0, IST).toInstant();
    }

    @BeforeEach
    void start() {
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) { watched.add(s); }
            public void unwatch(String s) { watched.remove(s); }
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            public boolean simulated() { return true; }
        };
        Clock clock = new Clock() {
            public ZoneId getZone() { return IST; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
        engine = new TradingEngine(Settings.builder().build(), feed, store, (text, id) -> {}, clock,
                ChannelHandlerTest.contracts());
        engine.setTape((callId, symbol, price, when) -> {
            tapedCalls.add(callId);
            tape.add(symbol + " " + price.toPlainString() + " " + when.atZone(IST).toLocalTime());
        });
        engine.start();
        channel = new ChannelHandler(engine, (text, id) -> {}, new ChannelHandlerTest.MemoryLog());
    }

    private void post(String text) {
        channel.onPost(new ChannelPost(nextEvent, -100L, nextEvent, null, "NEW", text, now));
        nextEvent++;
    }

    private void price(String value) {
        market.put("S82700", new BigDecimal(value));
        engine.onPrices();
    }

    @Test
    void fromTheBuyUntilSquareOffWithRepeatsSkipped() {
        market.put("S82700", new BigDecimal("161"));
        post(ChannelFormatsTest.POST_1);
        price("161"); // the same price again: skipped
        now = at(10, 1);
        price("170");
        price("180"); // T1, PROTECT and the account sell; STEP and LOCK carry on
        price("175"); // LOCK sells
        price("160"); // STEP sells at its raised stop: every position is closed now
        TradeCall call = store.saved.get(0);
        assertTrue(call.positions.stream().noneMatch(Position::isOpen));
        price("165"); // still recorded: the tape runs until square-off
        assertTrue(watched.contains("S82700"));
        now = at(15, 10);
        price("166"); // the square-off price is the last one
        assertFalse(watched.contains("S82700"));
        now = at(15, 11);
        price("170");
        assertEquals(List.of("S82700 161 10:00", "S82700 170 10:01", "S82700 180 10:01", "S82700 175 10:01",
                "S82700 160 10:01", "S82700 165 10:01", "S82700 166 15:10"), tape);
        assertTrue(tapedCalls.stream().allMatch(call.id::equals));
    }

    @Test
    void watchOnlyCallsAreRecordedTooAndWaitingCallsFromTheirPost() {
        market.put("S82500", new BigDecimal("126"));
        post(ChannelFormatsTest.POST_2 + "\nBTST");
        assertTrue(store.saved.get(0).watchOnly);
        market.put("S82700", new BigDecimal("150")); // below the entry window: waiting, recorded from the post
        post(ChannelFormatsTest.POST_1);
        engine.onPrices();
        assertEquals(List.of("S82500 126 10:00", "S82700 150 10:00"), tape);
        // Cancelled before it was bought (stop loss): no longer recorded.
        market.put("S82700", new BigDecimal("99"));
        engine.onPrices();
        market.put("S82700", new BigDecimal("120"));
        engine.onPrices();
        assertEquals(List.of("S82500 126 10:00", "S82700 150 10:00"), tape);
    }

    @Test
    void afterARestartTodaysBoughtCallsAreWatchedAgainForTheTape() {
        market.put("S82700", new BigDecimal("161"));
        post(ChannelFormatsTest.POST_1);
        engine.exit("SENSEX");
        price("200"); // every comparison rule finishes at its last target
        assertTrue(store.saved.get(0).positions.stream().noneMatch(Position::isOpen));
        watched.clear();
        start(); // the restart
        assertTrue(watched.contains("S82700"));
        price("201");
        assertEquals("S82700 201 10:00", tape.get(tape.size() - 1));
    }
}
