package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
 * Posts the channel deletes (owner, 30 Dec 2026): a call deleted before it was bought is cancelled; deleted after,
 * the trade and its stop are kept. Nothing is removed: the call and its post are marked "DELETED BY CHANNEL" with the
 * time and our real result. The channel's score counts only calls recorded live since 28 Dec 2026.
 */
class DeletedCallTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String SYMBOL = "SENSEX26DEC83100CE";

    private Instant now = at(9, 47, 8);
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private List<Store.RuleResult> ruleResults = List.of();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore() {
        @Override
        public List<RuleResult> ruleResults() {
            return ruleResults;
        }
    };
    private final SplitCallTest.SplitLog log = new SplitCallTest.SplitLog();
    private TradingEngine engine;
    private ChannelHandler channel;
    private long event = 1000;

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

    private long post(long message, String text) {
        long id = event++;
        channel.onPost(new ChannelPost(id, -100L, message, null, "NEW", text, now));
        return id;
    }

    private void delete(long message) {
        channel.onPost(new ChannelPost(event++, -100L, message, null, "DELETE", "", null));
    }

    private void price(String value) {
        market.put(SYMBOL, bd(value));
        engine.onPrices();
    }

    @Test
    void deletedBeforeItWasBoughtIsCancelledAndKept() {
        market.put(SYMBOL, bd("222")); // above 210 ++, waiting
        long callPost = post(12348, RepeatCallTest.FIRST);
        TradeCall call = store.saved.get(0);
        now = at(9, 52, 57);
        delete(12348);
        assertEquals(TradeCall.Status.CANCELLED, call.status);
        assertEquals("deleted by the channel before it was bought", call.note);
        assertEquals(now, call.deletedAt);
        assertEquals(now, log.deleted.get(callPost), "the post is marked, never removed");
        assertEquals(ChannelHandler.DELETED, log.last().decision());
        assertEquals("DELETE", log.last().kind());
        assertEquals(callPost, log.last().linkedEvent());
        assertTrue(log.entries.stream().anyMatch(e -> e.post().eventId() == callPost), "the call post is still there");
        price("205");
        assertEquals(TradeCall.Status.CANCELLED, call.status, "never bought after the delete");
    }

    @Test
    void deletedAfterItWasBoughtKeepsTheTradeAndItsStop() {
        market.put(SYMBOL, bd("212"));
        post(12348, RepeatCallTest.FIRST);
        TradeCall call = store.saved.get(0);
        now = at(9, 52, 57);
        delete(12348);
        assertEquals(TradeCall.Status.OPEN, call.status);
        assertEquals(0, bd("160").compareTo(call.main().stop));
        assertEquals(at(9, 52, 57), call.deletedAt);
        assertTrue(log.last().reason().contains("the trade and its stop loss are kept"), log.last().reason());

        now = at(10, 17, 55);
        price("150"); // the stop loss, after the delete
        assertEquals(TradeCall.Status.CLOSED, call.status);
        DeletedCalls.Summary d = DeletedCalls.of(List.of(call));
        assertEquals(1, d.losing());
        assertEquals(1, d.beforeResult());
        assertNull(d.rows().get(0).minutesAfter());
        assertTrue(d.rows().get(0).result().signum() < 0);
    }

    @Test
    void aWinnerDeletedAfterItsResultShowsTheMinutes() {
        market.put(SYMBOL, bd("212"));
        post(12348, RepeatCallTest.FIRST);
        TradeCall call = store.saved.get(0);
        now = at(9, 55, 0);
        price("231"); // target 1
        assertEquals(TradeCall.Status.CLOSED, call.status);
        now = at(10, 5, 0);
        delete(12348);
        assertTrue(log.last().reason().contains("already closed; its result is kept"), log.last().reason());
        DeletedCalls.Summary d = DeletedCalls.of(List.of(call));
        assertEquals(1, d.winning());
        assertEquals(10L, d.rows().get(0).minutesAfter());
        assertTrue(d.rows().get(0).result().signum() > 0);
    }

    @Test
    void deletingARepeatedPostDoesNotMarkTheOpenCall() {
        market.put(SYMBOL, bd("212"));
        post(12348, RepeatCallTest.FIRST);
        now = at(9, 52, 52);
        post(12349, RepeatCallTest.SECOND);
        now = at(10, 27, 10);
        delete(12349);
        assertNull(store.saved.get(0).deletedAt);
        assertEquals("not a call that was followed; recorded", log.last().reason());
    }

    @Test
    void aSplitCallWhosePostIsDeletedWhileWaitingIsGivenUp() {
        long header = post(12320, "📊 SENSEX 83100 CALL BUY ABOVE ₹210+");
        delete(12320);
        assertEquals("split call: one of its posts was deleted by the channel", log.finished.get(header)[2]);
        post(12321, "TGT 230/250/270++");
        post(12322, "SL 160");
        assertTrue(store.saved.isEmpty());
    }

    @Test
    void aDeleteOfAPostNeverReadIsOnlyRecorded() {
        delete(999);
        assertEquals(ChannelHandler.DELETED, log.last().decision());
        assertEquals("a post that was never read", log.last().reason());
    }

    @Test
    void theChannelsScoreUsesOnlyCallsRecordedLiveSince28December() {
        Instant older = ZonedDateTime.of(2026, 12, 27, 10, 0, 0, 0, IST).toInstant();
        Instant live = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant();
        ruleResults = List.of(new Store.RuleResult(ExitRule.T1, bd("-500"), true, Tag.NORMAL, older),
                new Store.RuleResult(ExitRule.T1, bd("300"), true, Tag.NORMAL, live));
        RuleReport.Stats t1 = engine.snapshot().channelRules().stream().filter(s -> s.rule() == ExitRule.T1).findFirst().orElseThrow();
        assertEquals(1, t1.trades());
        assertEquals(0, bd("300").compareTo(t1.net()));

        // Older posts are still read, for the "may be incomplete" history.
        Map<LocalDate, Integer> days = ChannelReader.callsByDay(List.of(
                new ChannelPost(1, -100, 11898, null, "NEW", "SENSEX 83600 PUT BUY ABOVE ₹55-60", Instant.parse("2026-12-17T09:06:19Z")),
                new ChannelPost(2, -100, 11899, null, "NEW", "TGT 70/80/100++", Instant.parse("2026-12-17T09:06:19Z")),
                new ChannelPost(3, -100, 11900, null, "NEW", "SL 40", Instant.parse("2026-12-17T09:06:19Z")),
                new ChannelPost(4, -100, 11901, null, "NEW", "Boom boom", Instant.parse("2026-12-17T09:07:00Z"))), IST);
        assertEquals(Map.of(LocalDate.of(2026, 12, 17), 1), days);
    }
}
