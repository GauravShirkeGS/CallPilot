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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The owner's one account (27 Dec 2026): SMALL, capital 15,000, floor 10,500, 1 lot a trade, 1 trade at a time, 3 a
 * day, risk 2,100 a trade and 2,100 a day, NORMAL and RISKY traded. Everything else is watch only.
 */
class AccountTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private Instant now = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private final ChannelHandlerTest.MemoryLog log = new ChannelHandlerTest.MemoryLog();
    private TradingEngine engine;
    private ChannelHandler channel;
    private long nextEvent = 1;

    @BeforeEach
    void setUp() {
        start();
    }

    private void start() {
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) {}
            public void unwatch(String s) {}
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            public boolean simulated() { return true; }
            public void setPrice(String s, BigDecimal p) { market.put(s, p); }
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

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private PostLog.Entry post(String text) {
        channel.onPost(new ChannelPost(nextEvent, -100L, nextEvent, null, "NEW", text, now));
        nextEvent++;
        return log.last();
    }

    private TradeCall call() {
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
    void theThreeChannelPostsEachBuyOneLotAndTheCommodityIsRefused() {
        market.put("S82700", bd("161"));
        assertEquals("ACCEPTED", post(ChannelFormatsTest.POST_1).decision());
        assertEquals(20, call().main().quantity);
        engine.exit("SENSEX");

        market.put("S82500", bd("126"));
        assertEquals("ACCEPTED", post(ChannelFormatsTest.POST_2).decision());
        assertEquals(20, call().main().quantity);
        engine.exit("SENSEX");

        market.put("S82400", bd("175"));
        PostLog.Entry risky = post(ChannelFormatsTest.POST_3);
        assertEquals("ACCEPTED", risky.decision());
        assertEquals(Tag.RISKY, call().tag); // RISKY is traded, and kept apart by its tag
        assertEquals(20, call().main().quantity);
        engine.exit("SENSEX");

        PostLog.Entry crude = post(ChannelFormatsTest.POST_4);
        assertEquals("REFUSED", crude.decision());
        assertTrue(crude.reason().contains("commodity"), crude.reason());
        assertEquals(3, store.saved.size());
    }

    @Test
    void onlyOneTradeAtATimeAndThreeADayTheRestIsWatched() {
        market.put("S82700", bd("161"));
        market.put("S82500", bd("126"));
        market.put("S82400", bd("175"));
        post(ChannelFormatsTest.POST_1);
        PostLog.Entry second = post(ChannelFormatsTest.POST_2);
        assertEquals("WATCH ONLY", second.decision());
        assertTrue(second.reason().contains("Only 1 trade at a time"), second.reason());
        assertTrue(call().watchOnly);
        assertEquals(20, call().main().quantity); // what 1 lot would make

        engine.exit("SENSEX 82700 PE");
        price("S82500", "150"); // the watched call meets its target: never the account's money
        post(ChannelFormatsTest.POST_3);
        engine.exit("SENSEX");
        market.put("S82700", bd("161"));
        post(ChannelFormatsTest.POST_1);
        engine.exit("SENSEX");
        // Three account trades today: 82700, 82400, 82700 again. The fourth is watched. (82500 is still watched with
        // its one lot trailing, and one watched copy per contract is enough, so the fourth uses 82400.)
        PostLog.Entry fourth = post(ChannelFormatsTest.POST_3);
        assertEquals("WATCH ONLY", fourth.decision());
        assertTrue(fourth.reason().contains("Daily limit of 3 trades reached"), fourth.reason());
        assertEquals(3, engine.snapshot().tradesToday());
    }

    @Test
    void btstStocksAndCallsOverTheRiskLimitAreWatchOnly() {
        market.put("S82500", bd("126"));
        PostLog.Entry btst = post(ChannelFormatsTest.POST_2 + "\nBTST");
        assertEquals("WATCH ONLY", btst.decision());
        assertTrue(btst.reason().contains("BTST calls are never traded"), btst.reason());
        engine.onPrices();

        market.put("S82700", bd("300"));
        PostLog.Entry big = post("Sensex 82700 pe\nBuy 300\nTg 400\nSl 150");
        assertEquals("WATCH ONLY", big.decision());
        assertTrue(big.reason().contains("1 lot (20) of SENSEX 82700 PE 31 DEC 2026 risks ₹3,000.00 (from ₹300.00 "
                + "to the stop loss ₹150.00). Limit: ₹2,100.00 per trade."), big.reason());

        market.put("TATASTEEL", bd("150"));
        PostLog.Entry stock = post("BUY TATASTEEL ENTRY 150 SL 146 TARGET 158");
        assertEquals("WATCH ONLY", stock.decision());
        assertTrue(stock.reason().contains("Stock calls are not traded"), stock.reason());
        assertEquals(1, call().main().quantity); // a stock's lot is 1 share

        assertTrue(store.saved.stream().allMatch(c -> c.watchOnly));
        assertTrue(engine.liveCalls().isEmpty());
        assertTrue(sent.stream().noneMatch(s -> s.startsWith("PAPER BUY")), sent.toString());
    }

    @Test
    void watchedResultsNeverChangeTheAccount() {
        market.put("S82500", bd("126"));
        post(ChannelFormatsTest.POST_2 + "\nBTST");
        price("S82500", "90"); // the watched call hits its stop loss
        assertFalse(call().main().isOpen());
        assertTrue(call().main().net().signum() < 0);
        TradingEngine.Account a = engine.snapshot().account();
        assertMoney("15000", a.total());
        assertMoney("0", engine.snapshot().realisedToday());
        assertTrue(sent.stream().noneMatch(s -> s.startsWith("PAPER SELL")), sent.toString());
    }

    @Test
    void totalPurseAndSetAside() {
        store.pastResult = bd("1000");
        start();
        TradingEngine.Account up = engine.snapshot().account();
        assertEquals("SMALL", up.name());
        assertMoney("16000", up.total());
        assertMoney("15000", up.purse()); // never more than the capital
        assertMoney("1000", up.setAside());

        store.pastResult = bd("-2000");
        start();
        TradingEngine.Account down = engine.snapshot().account();
        assertMoney("13000", down.total());
        assertMoney("13000", down.purse());
        assertMoney("0", down.setAside());
        assertTrue(engine.status().contains("Account SMALL: total ₹13,000.00, purse ₹13,000.00"), engine.status());
    }

    @Test
    void fallingToTheFloorStopsNewTradesUntilResume() {
        store.pastResult = bd("-4400"); // total 10,600
        start();
        market.put("S82700", bd("160"));
        post(ChannelFormatsTest.POST_1);
        price("S82700", "100"); // stop loss: -1,200 and charges, total below 10,500
        assertTrue(engine.snapshot().account().paused());
        assertTrue(store.paused);
        assertTrue(sent.stream().anyMatch(s -> s.contains("fell to the floor of ₹10,500.00")), sent.toString());

        start(); // the stop survives a restart
        market.put("S82500", bd("126"));
        PostLog.Entry watched = post("Sensex 82500 pe\nBuy 125\nTg 150\nSl 110");
        assertEquals("WATCH ONLY", watched.decision());
        assertTrue(watched.reason().contains("floor"), watched.reason());

        engine.resume(now);
        assertFalse(store.paused);
        market.put("S82400", bd("126"));
        assertEquals("ACCEPTED", post("Sensex 82400 pe\nBuy 125\nTg 150\nSl 110").decision());
    }
}
