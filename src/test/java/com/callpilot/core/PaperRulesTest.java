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
 * The paper account's rules from 30 Dec 2026: no daily loss limit and no daily count, risk 3,000 a trade, the most
 * lots that fit both the purse and that risk (at least 1), the highest buy price lowered when 1 lot does not fit at the
 * top, skipped only if the bottom does not fit, and the floor only a warning. SENSEX lots of 20.
 */
class PaperRulesTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private Instant now = ZonedDateTime.of(2026, 12, 30, 10, 0, 0, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private TradingEngine engine;

    static Settings paperRules() {
        return Settings.builder().maxRiskPerTrade(new BigDecimal("3000")).maxDailyLoss(BigDecimal.ZERO).maxTradesPerDay(0)
                .fitLots(true).floorStops(false).build();
    }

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
        engine = new TradingEngine(paperRules(), feed, store, (text, id) -> sent.add(text), clock, ChannelHandlerTest.contracts());
        engine.start();
    }

    private TradingEngine.Accepted call(String text) {
        Command.Buy buy = ((ChannelPostParser.Result.Call) new ChannelPostParser().parse(text)).buy();
        return engine.accept(buy, text, now);
    }

    private TradeCall last() {
        return store.saved.get(store.saved.size() - 1);
    }

    private void price(String symbol, String value) {
        market.put(symbol, bd(value));
        engine.onPrices();
    }

    @Test
    void buysTheMostLotsThatFitThePurseAndTheRisk() {
        // 160 ++ up to 163.20; 1 lot risks 63.20 x 20 = 1,264, so 2 lots fit 3,000; the purse could pay for 4.
        TradingEngine.Accepted a = call(ChannelFormatsTest.POST_1);
        assertTrue(a.message().startsWith("Accepted: 2 lots (40), waiting"), a.message());
        price("S82700", "161");
        TradeCall c = last();
        assertEquals(40, c.main().quantity);
        assertEquals(40, c.planQty);
        // The background tests are 1 lot each.
        assertTrue(c.positions.stream().filter(p -> !p.main).allMatch(p -> p.quantity == 20));
    }

    @Test
    void theHighestBuyPriceIsLoweredUntil1LotFits() {
        // At 200, 1 lot risks 160 x 20 = 3,200: the highest buy price comes down to 40 + 3,000 / 20 = 190.
        TradingEngine.Accepted a = call("Sensex 82500 pe\nBuy - 180 - 200\nTg - 250\nSl 40");
        assertTrue(a.message().contains("from ₹180.00 to ₹190.00 (highest buy price lowered so 1 lot fits)"), a.message());
        TradeCall c = last();
        assertEquals(0, bd("190").compareTo(c.maxBuy));
        price("S82500", "195");
        assertNull(c.main());
        price("S82500", "189");
        assertEquals(20, c.main().quantity);
        assertTrue(c.main().openRisk().compareTo(bd("3000")) <= 0);
    }

    @Test
    void skippedOnlyIfTheBottomOfTheEntryDoesNotFit() {
        // Even at 200, 1 lot risks 3,200.
        TradingEngine.Accepted a = call("Sensex 82500 pe\nBuy - 200 - 210\nTg - 250\nSl 40");
        assertTrue(a.watchOnly());
        assertTrue(last().watchReason.startsWith("Even at the bottom of the entry (₹200.00) 1 lot"), last().watchReason);
    }

    @Test
    void noDailyLimitsAndTheFloorIsOnlyAWarning() {
        store.pastResult = bd("-4000"); // total 11,000
        engine.start();
        for (int i = 0; i < 4; i++) {
            call(ChannelFormatsTest.POST_1);
            price("S82700", "161");
            price("S82700", "99"); // stop loss: about -1,250 a lot
            assertFalse(last().watchOnly, "trade " + (i + 1) + ": " + last().watchReason);
            market.remove("S82700");
        }
        assertTrue(sent.stream().filter(s -> s.startsWith("WARNING: the account total")).count() == 1, sent.toString());
        assertTrue(engine.status().contains("Risk left today: no daily loss limit"));
        assertFalse(engine.snapshot().account().paused());
    }
}
