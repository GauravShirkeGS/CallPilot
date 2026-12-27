package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/** The engine with a live price feed: separate prices for buying and selling, and no price when it is stale. */
class LivePriceEngineTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String SENSEX_CE = "SENSEX26DEC82000CE";
    private static final String CALL = "Sensex 82000 ce\nBuy 420\nTgt 500\nSl 380";

    private Instant now = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant();
    private final List<String> sent = new ArrayList<>();
    private final CountingStore store = new CountingStore();
    private final LiveFeed feed = new LiveFeed();
    private TradingEngine engine;
    private CommandHandler bot;
    private ChannelHandler channel;

    static final class CountingStore extends TradingEngineTest.MemoryStore {
        int saves;

        @Override
        public void save(TradeCall c) {
            saves++;
            super.save(c);
        }
    }

    /** last = latest(), entry = a recent trade, exit = what a sale gets (the bid when the contract is quiet). */
    static final class LiveFeed implements PriceFeed {
        final Map<String, BigDecimal> last = new HashMap<>();
        final Map<String, BigDecimal> entry = new HashMap<>();
        final Map<String, BigDecimal> exit = new HashMap<>();
        final List<Instrument> watched = new ArrayList<>();

        void trade(String symbol, String price) {
            last.put(symbol, new BigDecimal(price));
            entry.put(symbol, new BigDecimal(price));
            exit.put(symbol, new BigDecimal(price));
        }

        /** A quote of a contract whose last trade is old: no buying, selling at the bid. */
        void quiet(String symbol, String lastTrade, String bid) {
            last.put(symbol, new BigDecimal(lastTrade));
            entry.remove(symbol);
            exit.put(symbol, new BigDecimal(bid));
        }

        void gone(String symbol) {
            last.remove(symbol);
            entry.remove(symbol);
            exit.remove(symbol);
        }

        public void watch(String s, BigDecimal reference) {
            throw new AssertionError("a live feed must get the exchange and token");
        }

        public void watch(Instrument i, BigDecimal reference) {
            watched.add(i);
        }

        public void unwatch(String s) {
        }

        public Optional<BigDecimal> latest(String s) {
            return Optional.ofNullable(last.get(s));
        }

        public Optional<BigDecimal> entryPrice(String s) {
            return Optional.ofNullable(entry.get(s));
        }

        public Optional<BigDecimal> exitPrice(String s) {
            return Optional.ofNullable(exit.get(s));
        }

        public boolean simulated() {
            return false;
        }
    }

    @BeforeEach
    void setUp() {
        start();
    }

    private void start() {
        Settings settings = Settings.builder().capital(bd("10000")).floor(BigDecimal.ZERO).maxTradesPerDay(0)
                .maxRiskPerTrade(bd("1000")).maxDailyLoss(bd("2000")).tradeStocks(true).enforceMarketHours(true)
                .holidays(Set.of(LocalDate.of(2026, 12, 25))).build();
        ContractList book = new ContractList(SampleContracts.TODAY, SampleContracts.ALL,
                List.of(new Stock("TATASTEEL", "NSE", "3499", "TATASTEEL-EQ", bd("0.01"))));
        Clock clock = new Clock() {
            public ZoneId getZone() { return IST; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now; }
        };
        engine = new TradingEngine(settings, feed, store, (text, id) -> sent.add(text), clock, book);
        engine.start();
        bot = new CommandHandler(engine);
        channel = new ChannelHandler(engine, (text, id) -> sent.add(text));
    }

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private TradeCall call() {
        return store.saved.get(store.saved.size() - 1);
    }

    private void at(int hour, int minute) {
        now = ZonedDateTime.of(LocalDate.ofInstant(now, IST), LocalTime.of(hour, minute), IST).toInstant();
    }

    private long sentContaining(String part) {
        return sent.stream().filter(s -> s.contains(part)).count();
    }

    private void openSensex() {
        feed.trade(SENSEX_CE, "420");
        channel.onPost("NEW", CALL, now);
        assertEquals(TradeCall.Status.OPEN, call().status);
    }

    @Test
    void aNewCallWaitsForItsFirstLivePriceAndSubscribesTheExactContract() {
        channel.onPost("NEW", CALL, now);
        assertEquals(TradeCall.Status.WAITING, call().status);
        assertEquals(new Instrument(SENSEX_CE, "BFO", "1001", null), feed.watched.get(0));

        feed.quiet(SENSEX_CE, "420", "419");
        engine.onPrices();
        assertEquals(TradeCall.Status.WAITING, call().status, "never bought on an old trade");

        feed.trade(SENSEX_CE, "420.50");
        engine.onPrices();
        assertEquals(TradeCall.Status.OPEN, call().status);
        assertEquals(bd("420.50"), call().main().buyPrice);
    }

    @Test
    void aStockMustBeInAngelOnesListAndIsSubscribedByItsToken() {
        assertTrue(bot.handle("BUY NOSUCHSTOCK\nENTRY 150\nSL 146\nTARGET 158", now).contains("not an NSE stock"));
        assertTrue(feed.watched.isEmpty());

        bot.handle("BUY TATASTEEL\nENTRY 150\nSL 146\nTARGET 158", now);
        assertEquals(new Instrument("TATASTEEL", "NSE", "3499", bd("0.01")), feed.watched.get(0));
        assertEquals("3499", call().stock.token());
    }

    @Test
    void aQuietContractIsSoldAtTheBestBid() {
        openSensex();
        feed.quiet(SENSEX_CE, "390", "379");
        engine.onPrices();
        assertEquals(TradeCall.Status.CLOSED, call().status);
        assertTrue(call().main().exitReason.contains("Stop"), call().main().exitReason);
    }

    @Test
    void priceIsRefusedWithLivePrices() {
        openSensex();
        assertTrue(bot.handle("PRICE SENSEX 450", now).contains("only works with simulated prices"));
        assertTrue(engine.status().contains("LIVE Angel One prices"));
    }

    @Test
    void warnsOnceWhenPricesStopAndOnceWhenTheyAreBack() {
        openSensex();
        now = now.plusSeconds(61);
        feed.gone(SENSEX_CE);
        engine.onPrices();
        engine.onPrices();
        assertEquals(1, sentContaining("WARNING: no live price for SENSEX 82000 CE"));
        feed.trade(SENSEX_CE, "421");
        engine.onPrices();
        assertEquals(1, sentContaining("Prices for SENSEX 82000 CE 31 DEC 2026 are back"));
        assertEquals(TradeCall.Status.OPEN, call().status);
    }

    @Test
    void noWarningInTheFirstMinuteWhileTheFeedConnects() {
        openSensex();
        feed.gone(SENSEX_CE);
        engine.onPrices();
        assertEquals(0, sentContaining("WARNING"));
    }

    @Test
    void anExpiredOptionWithoutAValidPriceIsUnreliableAndLeftOutOfResults() {
        now = ZonedDateTime.of(2026, 12, 31, 10, 0, 0, 0, IST).toInstant(); // expiry day of SENSEX 82000 CE 31 DEC
        start();
        openSensex();
        assertEquals(LocalDate.of(2026, 12, 31), call().contract.expiry());
        feed.gone(SENSEX_CE);
        at(15, 10);
        engine.onPrices();
        assertEquals(1, sentContaining("should be closed now, but there is no price"));
        assertEquals(TradeCall.Status.OPEN, call().status);

        at(15, 31);
        engine.onPrices();
        assertEquals(TradeCall.Status.CLOSED, call().status);
        assertTrue(call().unreliable);
        assertEquals(1, sentContaining("closed WITHOUT a valid price"));
        assertEquals(0, engine.snapshot().realisedToday().signum(), "left out of the results");
        assertTrue(engine.snapshot().riskLeft().compareTo(bd("2000")) < 0, "its loss still counts against the daily limit");
    }

    @Test
    void pricesAreNotWrittenToTheDatabaseOnEveryTick() {
        openSensex();
        int before = store.saves;
        for (int i = 0; i < 100; i++) {
            now = now.plusMillis(100);
            feed.trade(SENSEX_CE, new BigDecimal("421").add(BigDecimal.valueOf(i % 10, 1)).toPlainString());
            engine.onPrices();
        }
        assertTrue(store.saves - before <= 2, "saves: " + (store.saves - before));
        // A stop loss that moves is saved at once.
        feed.trade(SENSEX_CE, "460");
        int beforeStop = store.saves;
        engine.onPrices();
        assertEquals(bd("420"), call().main().stop, "stop moved to the entry at 1R");
        assertEquals(beforeStop + 1, store.saves);
    }
}
