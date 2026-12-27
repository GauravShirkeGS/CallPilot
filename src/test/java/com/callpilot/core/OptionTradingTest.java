package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Option calls with the account limits: ₹10,000 capital, ₹1,000 risk per trade, ₹2,000 a day, 1 trade at a time. */
class OptionTradingTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String SENSEX_CE = "SENSEX26DEC82000CE";
    private static final String NIFTY_PE = "NIFTY29DEC2626000PE";
    private static final String EXAMPLE = "Sensex 82000 ce\nBuy 420\nTgt 500\nSl 380";

    /** Monday 28 Dec 2026, 10:00. */
    private Instant now = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private TradingEngine engine;
    private CommandHandler bot;
    private ChannelHandler channel;

    private final List<String> plans = new ArrayList<>();

    @BeforeEach
    void setUp() {
        start("10000", 1, SampleContracts.list());
        Plan.listener = plans::add;
    }

    @AfterEach
    void tearDown() {
        Plan.listener = null;
    }

    private String lastPlan() {
        return plans.get(plans.size() - 1);
    }

    private void assertPlan(String... parts) {
        for (String part : parts) {
            assertTrue(lastPlan().contains(part), "missing \"" + part + "\" in:\n" + lastPlan());
        }
    }

    private void start(String totalCapital, int maxOpenTrades, ContractBook book) {
        start(Settings.builder().capital(bd(totalCapital)).floor(BigDecimal.ZERO).maxOpenTrades(maxOpenTrades)
                .maxTradesPerDay(0).maxRiskPerTrade(bd("1000")).maxDailyLoss(bd("2000")).tradeStocks(true), book);
    }

    private void start(Settings.Builder builder, ContractBook book) {
        Settings settings = builder.build();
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
        engine = new TradingEngine(settings, feed, store, (text, id) -> sent.add(text), clock, book);
        engine.start();
        bot = new CommandHandler(engine);
        channel = new ChannelHandler(engine, (text, id) -> sent.add(text));
    }

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private String say(String text) {
        return bot.handle(text, now);
    }

    private void post(String text) {
        channel.onPost("NEW", text, now);
    }

    private void price(String symbol, String... values) {
        for (String v : values) {
            market.put(symbol, bd(v));
            engine.onPrices();
        }
    }

    private TradeCall call() {
        return store.saved.get(store.saved.size() - 1);
    }

    private String last() {
        return sent.get(sent.size() - 1);
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    @Test
    void ceCallFromTheChannelBuysOneLotOfTheNearestExpiry() {
        market.put(SENSEX_CE, bd("420"));
        post(EXAMPLE);
        TradeCall c = call();
        assertEquals(TradeCall.Status.OPEN, c.status);
        assertEquals("SENSEX", c.contract.underlying());
        assertMoney("82000", c.contract.strike());
        assertEquals(OptionType.CE, c.contract.type());
        assertEquals(LocalDate.of(2026, 12, 31), c.contract.expiry());
        assertEquals(20, c.contract.lotSize());
        assertEquals("BFO", c.contract.exchange());
        assertEquals("1001", c.contract.token());
        assertEquals(20, c.main().quantity); // risk 40 x 20 = 800, cost 8,400: 1 lot
        assertTrue(sent.stream().anyMatch(s -> s.contains("PAPER BUY 1 lot (20) SENSEX 82000 CE at ₹420.00 premium")
                && s.contains("Expiry 31 DEC 2026 · BFO · lot size 20")), sent.toString());
    }

    @Test
    void everyTradeBuysTheConfiguredLotsWhateverTheRiskAllows() {
        market.put(NIFTY_PE, bd("40"));
        assertEquals("Accepted.", say("BUY NIFTY 26000 PE AT 40 SL 37 TGT 50"));
        assertEquals(65, call().main().quantity); // 1 lot, although the risk would allow 5
        assertEquals(1, call().main().lots());
        say("EXIT NIFTY");
        start(Settings.builder().capital(bd("10000")).floor(BigDecimal.ZERO).lotsPerTrade(3).maxTradesPerDay(0)
                .maxRiskPerTrade(bd("1000")), SampleContracts.list());
        say("BUY NIFTY 26000 PE AT 40 SL 37 TGT 50");
        assertEquals(195, call().main().quantity);
        assertTrue(call().positions.stream().allMatch(p -> p.quantity % 65 == 0));
    }

    @Test
    void aGivenExpiryIsUsedAndAMissingOneIsRefused() {
        market.put("SENSEX2710782000CE", bd("380"));
        assertEquals("Accepted.", say("BUY SENSEX 82000 CE 7 JAN AT 380 SL 345 TGT 450"));
        assertEquals(LocalDate.of(2027, 1, 7), call().contract.expiry());
        assertEquals(25, call().main().quantity);
        say("EXIT SENSEX");
        String reply = say("BUY SENSEX 82000 CE 30 DEC AT 420 SL 380 TGT 500");
        assertTrue(reply.contains("no expiry on 30 DEC"), reply);
    }

    @Test
    void oneLotTooMuchIsRefusedWithItsCostAndRisk() {
        market.put(SENSEX_CE, bd("600"));
        String cost = say("BUY SENSEX 82000 CE AT 600 SL 560 TGT 700");
        assertTrue(cost.startsWith("WATCH ONLY") && cost.contains("1 lot (20) of SENSEX 82000 CE 31 DEC 2026 costs "
                + "₹12,120.00 at ₹606.00. The purse has ₹10,000.00."), cost);
        market.put("SENSEX26DEC82500CE", bd("300"));
        String risk = say("BUY SENSEX 82500 CE AT 300 SL 240 TGT 360");
        assertTrue(risk.startsWith("WATCH ONLY") && risk.contains("risks ₹1,200.00")
                && risk.contains("Limit: ₹1,000.00 per trade"), risk);
        assertEquals(2, store.saved.size());
        assertTrue(store.saved.stream().allMatch(c -> c.watchOnly && c.main().quantity == 20));
        assertTrue(engine.liveCalls().isEmpty()); // watched calls are not the account's trades
    }

    @Test
    void oneLotSkipsTheHalfSaleAndTrailsTheFullLot() {
        market.put(SENSEX_CE, bd("420"));
        post(EXAMPLE);
        price(SENSEX_CE, "460");
        assertMoney("420", call().main().stop); // stop moved to the buy price at 1x risk
        assertTrue(say("HALF SENSEX").contains("Only 1 lot"));
        price(SENSEX_CE, "500");
        assertEquals(20, call().main().openQuantity); // target reached, nothing sold
        price(SENSEX_CE, "540", "500");
        assertFalse(call().main().isOpen());
        assertMoney("1600", call().main().gross); // (500 - 420) x 20
        assertEquals(TradeCall.Status.CLOSED, call().status);
    }

    @Test
    void halfIsSoldInWholeLots() {
        start(Settings.builder().capital(bd("10000")).floor(BigDecimal.ZERO).lotsPerTrade(3).maxTradesPerDay(0)
                .maxRiskPerTrade(bd("1000")), SampleContracts.list());
        market.put(NIFTY_PE, bd("40"));
        say("BUY NIFTY 26000 PE AT 40 SL 37 TGT 50");
        price(NIFTY_PE, "50");
        assertEquals(130, call().main().openQuantity); // 3 lots: 1 lot sold at the target, 2 trailed
        assertMoney("650", call().main().gross);
    }

    @Test
    void sensexExitActsOnlyWhenExactlyOneSensexTradeIsOpenAndNeverFromTheChannel() {
        start("20000", 2, SampleContracts.list());
        market.put(SENSEX_CE, bd("420"));
        market.put("SENSEX26DEC82500CE", bd("300"));
        say("BUY SENSEX 82000 CE AT 420 SL 380 TGT 500");
        say("BUY SENSEX 82500 CE AT 300 SL 270 TGT 360");
        assertEquals(2, store.saved.size());
        assertEquals(Set.of("SENSEX"), engine.liveCalls().keySet()); // channel posts know both as SENSEX
        assertTrue(say("EXIT SENSEX").contains("2 trades are active for SENSEX"));
        assertTrue(store.saved.stream().allMatch(c -> c.status == TradeCall.Status.OPEN));
        say("EXIT SENSEX 82500 CE");
        post("Sensex exit"); // channel posts never sell
        assertEquals(TradeCall.Status.OPEN, store.saved.get(0).status);
        say("EXIT SENSEX");
        assertTrue(store.saved.stream().allMatch(c -> c.status == TradeCall.Status.CLOSED));
    }

    @Test
    void totalCapitalCountsEveryOpenTrade() {
        start("10000", 2, SampleContracts.list());
        market.put(SENSEX_CE, bd("420"));
        market.put(NIFTY_PE, bd("40"));
        say("BUY SENSEX 82000 CE AT 420 SL 380 TGT 500");
        String reply = say("BUY NIFTY 26000 PE AT 40 SL 37 TGT 50");
        assertTrue(reply.contains("1 lot (65) of NIFTY 26000 PE") && reply.contains("costs ₹2,626.00 at ₹40.40")
                && reply.contains("The purse has ₹1,600.00"), reply);
    }

    @Test
    void onlyOneTradeAtATime() {
        market.put(SENSEX_CE, bd("420"));
        market.put(NIFTY_PE, bd("40"));
        say("BUY SENSEX 82000 CE AT 420 SL 380 TGT 500");
        String reply = say("BUY NIFTY 26000 PE AT 40 SL 37 TGT 50");
        assertTrue(reply.contains("Only 1 trade at a time"), reply);
    }

    @Test
    void optionIsClosedOnExpiryDayEvenWithMarketHoursOff() {
        market.put(SENSEX_CE, bd("420"));
        post(EXAMPLE);
        now = ZonedDateTime.of(2026, 12, 31, 15, 5, 0, 0, IST).toInstant();
        market.put("SENSEX26DEC82000PE", bd("300"));
        assertTrue(engine.status().contains("SENSEX 82000 CE 31 DEC 2026"));
        now = ZonedDateTime.of(2026, 12, 31, 15, 10, 0, 0, IST).toInstant();
        price(SENSEX_CE, "430");
        assertFalse(call().main().isOpen());
        assertEquals("Expiry day square-off", call().main().exitReason);
    }

    @Test
    void expiringContractIsNotBoughtAfterTheLastEntryTime() {
        start("10000", 1, SampleContracts.list());
        now = ZonedDateTime.of(2026, 12, 29, 15, 5, 0, 0, IST).toInstant();
        market.put(NIFTY_PE, bd("40"));
        assertTrue(say("BUY NIFTY 26000 PE AT 40 SL 37 TGT 50").contains("expires today"));
    }

    @Test
    void withoutAContractListOptionsAreRefusedButStocksWork() {
        start("10000", 1, ContractBook.NONE);
        market.put(SENSEX_CE, bd("420"));
        post(EXAMPLE);
        assertTrue(last().contains("not available"), last());
        market.put("TATASTEEL", bd("150"));
        assertEquals("Accepted.", say("BUY TATASTEEL\nENTRY 150\nSL 146\nTARGET 158"));
        assertEquals(1, call().main().quantity); // a stock's lot is 1 share
    }

    // ---- PLAN log ---------------------------------------------------------------------------

    @Test
    void planExplainsAChannelCallBeforeItIsTraded() {
        market.put(SENSEX_CE, bd("420"));
        post(EXAMPLE);
        assertPlan("PLAN for channel post \"Sensex 82000 ce / Buy 420 / Tgt 500 / Sl 380\"",
                "BUY option SENSEX 82000 CE, expiry nearest that has not passed",
                "entry ₹420.00, stop loss ₹380.00, target ₹500.00",
                "contract: SENSEX 82000 CE 31 DEC 2026 · BFO · lot 20 · token 1001",
                "from ₹415.80 to ₹424.20",
                "size: 1 lot (20), cost up to ₹8,484.00, risk ₹800.00", "decision: BUY for account SMALL");
        assertEquals(TradeCall.Status.OPEN, call().status);
    }

    @Test
    void planShowsWhyACallWillBeRefusedAndChangesNothing() {
        market.put(SENSEX_CE, bd("600"));
        say("BUY SENSEX 82000 CE AT 600 SL 560 TGT 700");
        assertPlan("PLAN for bot message", "size: 1 lot (20), cost up to ₹12,120.00, risk ₹800.00",
                "WATCH ONLY (1 lot, not part of the account): 1 lot (20) of SENSEX 82000 CE 31 DEC 2026 costs");
        say("BUY SENSEX 82050 CE AT 420 SL 380 TGT 500");
        assertPlan("contract: NOT FOUND - there is no SENSEX 82050 CE", "WILL BE REFUSED");
        post("Sensex 82000 ce\nBuy 420\nTgt 500");
        assertPlan("not clear enough: no stop loss", "Nothing will be done");
        post("Good morning, market looks strong");
        assertPlan("Not a call and not an update");
        say("hello bhai");
        assertPlan("not understood");
        assertTrue(store.saved.stream().allMatch(c -> c.watchOnly)); // only the watched one
    }

    @Test
    void planForStocksExitsAndHalves() {
        market.put("TATASTEEL", bd("150"));
        say("BUY TATASTEEL ENTRY 150 SL 146 TARGET 158");
        assertPlan("BUY stock TATASTEEL", "from ₹149.55 to ₹150.45", "size: 1 share, cost up to ₹150.45");
        say("HALF TATASTEEL");
        assertPlan("Nothing: only 1 of TATASTEEL is open.");
        say("EXIT TATASTEEL");
        market.put(SENSEX_CE, bd("420"));
        post(EXAMPLE);
        post("Sensex exit");
        assertPlan("Not a call and not an update");
        say("EXIT SENSEX");
        assertPlan("Sell all 1 lot (20) of SENSEX 82000 CE 31 DEC 2026 at the current price (now ₹420.00)");
        say("EXIT SENSEX");
        assertPlan("Nothing: There is no active trade in SENSEX");
    }
}
