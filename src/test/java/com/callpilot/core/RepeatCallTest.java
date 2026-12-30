package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The same option called again on the same day (owner, 30 Dec 2026), with today's posts: SENSEX 83100 CE "Buy - 210 ++"
 * at 09:47:08 and "Buy - 190 - 200 ++" at 09:52:52. Not bought yet: the new call replaces the old one. Bought and
 * still open: never buy more. Already closed: one second try per option per day, counted once in the channel's score.
 */
class RepeatCallTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String SYMBOL = "SENSEX26DEC83100CE";
    static final String FIRST = "Sensex 83100 ce\n\nBuy - 210 ++\n\nTg  - 230 / 250 / 270 ++\n\nSl - 160";
    static final String SECOND = "Sensex 83100 ce\n\nBuy - 190 - 200  ++\n\nTg  - 230 / 250 / 270 ++\n\nSl - 160";

    private Instant now = at(9, 47, 8);
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private final SplitCallTest.SplitLog log = new SplitCallTest.SplitLog();
    private TradingEngine engine;
    private ChannelHandler channel;

    private static Instant at(int h, int m, int s) {
        return ZonedDateTime.of(2026, 12, 30, h, m, s, 0, IST).toInstant();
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
        ContractList contracts = new ContractList(LocalDate.of(2026, 12, 30), List.of(
                new Contract("SENSEX", bd("83100"), OptionType.CE, LocalDate.of(2026, 12, 31), 20, "BFO", SYMBOL, SYMBOL)));
        engine = new TradingEngine(PaperRulesTest.paperRules(), feed, store, (text, id) -> sent.add(text), clock, contracts);
        engine.start();
        channel = new ChannelHandler(engine, (text, id) -> sent.add(text), log);
    }

    private void post(long message, Long replyTo, String text) {
        channel.onPost(new ChannelPost(message, -100L, message, replyTo, "NEW", text, now));
    }

    private void price(String value) {
        market.put(SYMBOL, bd(value));
        engine.onPrices();
    }

    @Test
    void boughtAndStillOpenTodaysCaseIsNeverBoughtAgain() {
        market.put(SYMBOL, bd("212"));
        post(12348, null, FIRST);
        TradeCall first = store.saved.get(0);
        assertEquals(TradeCall.Status.OPEN, first.status);
        assertEquals(40, first.main().quantity);

        now = at(9, 52, 52);
        price("196");
        post(12349, null, SECOND);
        assertEquals(1, store.saved.size(), "no second call");
        assertEquals(ChannelHandler.REPEAT, log.last().decision());
        assertEquals(first.id, log.last().callId());
        assertEquals(0, bd("160").compareTo(first.main().stop), "the trade keeps its stop");
        assertEquals(40, first.main().quantity, "never buys more");

        // The channel's "Sl hit" replies to the repeated post: it is linked to the open call.
        now = at(10, 17, 55);
        post(12350, 12349L, "Sl hit 🎯");
        assertEquals(12349L, log.last().linkedEvent());
    }

    @Test
    void notBoughtYetTheNewCallReplacesTheOldOne() {
        market.put(SYMBOL, bd("222")); // above 210 ++ (up to 214.20), not bought
        post(12348, null, FIRST);
        TradeCall first = store.saved.get(0);
        assertEquals(TradeCall.Status.WAITING, first.status);

        now = at(9, 52, 52);
        post(12349, null, SECOND);
        assertEquals(TradeCall.Status.CANCELLED, first.status);
        assertEquals("replaced by a newer call for the same option", first.note);
        TradeCall second = store.saved.get(1);
        assertEquals(false, second.watchOnly, "the replaced call no longer blocks it");
        assertEquals("ACCEPTED", log.last().decision());
        assertNull(second.repeatOf);
        price("195");
        assertEquals(TradeCall.Status.OPEN, second.status);
    }

    @Test
    void alreadyClosedAllowsOneSecondTryPerOptionPerDay() {
        market.put(SYMBOL, bd("212"));
        post(12348, null, FIRST);
        TradeCall first = store.saved.get(0);
        price("150"); // stop loss
        assertEquals(TradeCall.Status.CLOSED, first.status);

        now = at(9, 52, 52);
        market.put(SYMBOL, bd("195"));
        post(12349, null, SECOND);
        TradeCall second = store.saved.get(1);
        assertEquals(first.id, second.repeatOf);
        assertEquals("ACCEPTED", log.last().decision());
        price("150");
        assertEquals(TradeCall.Status.CLOSED, second.status);

        now = at(10, 30, 0);
        market.put(SYMBOL, bd("195"));
        post(12351, null, SECOND);
        assertEquals(2, store.saved.size());
        assertEquals("REFUSED", log.last().decision());
        assertEquals("already tried twice today: one second try per option per day", log.last().reason());

        // The channel's score counts the option once; the account counts both trades.
        LotComparison.Report r = LotComparison.of(List.of(first, second), PaperRulesTest.paperRules());
        assertEquals(1, r.all().stats().get(0).trades());
        assertEquals(2, r.account().stats().get(0).trades());
    }

    @Test
    void telegramBuysAreNotChanged() {
        market.put(SYMBOL, bd("212"));
        post(12348, null, FIRST);
        Command.Buy again = ((ChannelPostParser.Result.Call) new ChannelPostParser().parse(SECOND)).buy();
        assertTrue(engine.accept(again, "bot", now).watchOnly()); // the owner's own message: watched as before
    }
}
