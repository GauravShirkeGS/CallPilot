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
 * "Active", "Wait for active" and "Not active" (owner, 29 Dec 2026): three different updates. NOT_ACTIVE cancels a
 * call not bought yet and sells a bought one at the live price; the comparison positions carry on, recording what
 * the trade would have made without that exit. A price at target 1 before the buy cancels the call.
 */
class StatusUpdateTest {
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

    @Test
    void theThreeUpdatesAreReadApart() {
        assertEquals(Claim.Activity.ACTIVE, Claim.parse("Active 👍").activity());
        assertEquals(Claim.Activity.ACTIVE, Claim.parse("Activated ✅").activity());
        assertEquals(Claim.Activity.WAIT, Claim.parse("Wait for active 👍").activity());
        assertEquals(Claim.Activity.NOT_ACTIVE, Claim.parse("Not active ❌").activity());
        assertEquals(Claim.Activity.NOT_ACTIVE, Claim.parse("Not yet active").activity());
        assertEquals("not active", Claim.parse("Not active ❌").summary());
        assertNull(Claim.parse("60 to 90").activity());
    }

    @Test
    void notActiveBeforeTheBuyCancelsTheCall() {
        long callPost = post(ChannelFormatsTest.POST_1, null); // no price yet: waiting
        post("Wait for active 👍", callPost);
        assertEquals(now, call(0).waitAt);
        post("Not active ❌", callPost);
        assertEquals(TradeCall.Status.CANCELLED, call(0).status);
        assertEquals("the channel said NOT ACTIVE", call(0).note);
        assertEquals("STATUS UPDATE", log.last().decision());
        assertTrue(log.last().reason().contains("was not bought yet, so it was cancelled"), log.last().reason());
        price("S82700", "161");
        assertTrue(call(0).positions.isEmpty()); // never bought afterwards
    }

    @Test
    void notActiveAfterTheBuySellsAtTheLivePriceAndTheTestsCarryOn() {
        market.put("S82700", bd("161"));
        long callPost = post(ChannelFormatsTest.POST_1, null);
        TradeCall c = call(0);
        assertEquals(TradeCall.Status.OPEN, c.status);
        now = now.plusSeconds(180);
        market.put("S82700", bd("150"));
        post("Not active ❌", callPost);
        assertFalse(c.main().isOpen());
        assertEquals("Channel: NOT ACTIVE", c.main().exitReason);
        assertEquals(0, bd("150").compareTo(c.main().lastSellPrice));
        assertEquals(now, c.notActiveAt);
        assertTrue(sent.stream().anyMatch(s -> s.startsWith("PAPER SELL") && s.contains("NOT ACTIVE")), sent.toString());
        // Without this exit: the T1 comparison is still open, and later sells at target 1.
        Position t1 = c.positions.stream().filter(p -> !p.main && p.rule == ExitRule.T1).findFirst().orElseThrow();
        assertTrue(t1.isOpen());
        price("S82700", "180");
        assertFalse(t1.isOpen());
        assertEquals("Target 1", t1.exitReason);
    }

    @Test
    void withoutALivePriceItSellsAtTheNextOne() {
        market.put("S82700", bd("161"));
        long callPost = post(ChannelFormatsTest.POST_1, null);
        market.remove("S82700");
        post("Not active", callPost);
        assertTrue(call(0).main().isOpen());
        assertTrue(log.last().reason().contains("sold at the next one"), log.last().reason());
        price("S82700", "158");
        assertFalse(call(0).main().isOpen());
        assertEquals(0, bd("158").compareTo(call(0).main().lastSellPrice));
    }

    @Test
    void withoutAReplyTheLatestWaitingOrOpenCallUnlessANewerCallPostCameAfterIt() {
        post(ChannelFormatsTest.POST_1, null); // waiting
        post("Active 👍", null);
        assertEquals(now, call(0).activeAt);
        post("📊BANKNIFTY 62800 PUT BUY ABOVE ₹130-140+", null); // refused: a newer call post
        post("Not active ❌", null);
        assertEquals(TradeCall.Status.WAITING, call(0).status); // unclear: nothing done
        assertTrue(log.last().reason().startsWith("unclear which call: a newer call post came after"), log.last().reason());
    }

    @Test
    void withNoWaitingOrOpenCallNothingIsDone() {
        post("Not active ❌", null);
        assertEquals("unclear which call: no call is waiting or open. Nothing done", log.last().reason());
        assertTrue(store.saved.isEmpty());
    }

    @Test
    void ourPriceAtEachPostAndOneMinuteLaterIsSaved() {
        List<PostPrices.Check> saved = new ArrayList<>();
        engine.setPostPrices(saved::add);
        market.put("S82700", bd("158"));
        long callPost = post(ChannelFormatsTest.POST_1, null); // waits: 158 is below the entry
        post("Active 👍", callPost);
        now = now.plusSeconds(30);
        price("S82700", "159");
        assertTrue(saved.isEmpty());
        now = now.plusSeconds(31);
        price("S82700", "161");
        assertEquals(2, saved.size());
        assertEquals("call", saved.get(0).post());
        assertEquals("active", saved.get(1).post());
        assertEquals(0, bd("158").compareTo(saved.get(0).atPost()));
        assertEquals(0, bd("161").compareTo(saved.get(0).later()));
    }

    @Test
    void target1BeforeTheBuyCancelsTheCall() {
        post(ChannelFormatsTest.POST_1, null); // targets 180 / 200
        price("S82700", "181");
        assertEquals(TradeCall.Status.CANCELLED, call(0).status);
        assertEquals("the price (₹181.00) reached target 1 before it was bought", call(0).note);
    }
}
