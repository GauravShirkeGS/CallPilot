package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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

/** Channel posts end to end: every post saved with its decision, updates saved as claims and never traded. */
class ChannelHandlerTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long CHANNEL = -100L;
    private Instant now = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    final MemoryLog log = new MemoryLog();
    private TradingEngine engine;
    private ChannelHandler channel;
    private long nextEvent = 1;

    /** Saves entries in memory and answers the lookups like the database does. */
    static class MemoryLog implements PostLog {
        final List<Entry> entries = new ArrayList<>();

        public void save(Entry e) {
            entries.add(e);
        }

        public Optional<Long> callEvent(long channelId, long messageId) {
            return entries.stream().filter(e -> isCall(e) && e.post().channelId() == channelId
                    && e.post().messageId() == messageId).map(e -> e.post().eventId()).findFirst();
        }

        public List<Long> callEvents(long channelId, Instant from, Instant upTo) {
            return entries.stream().filter(e -> isCall(e) && e.post().channelId() == channelId
                    && !e.post().postedAt().isBefore(from) && !e.post().postedAt().isAfter(upTo))
                    .map(e -> e.post().eventId()).toList();
        }

        public Optional<java.util.UUID> callOf(long eventId) {
            return entries.stream().filter(e -> e.post().eventId() == eventId && e.callId() != null)
                    .map(Entry::callId).findFirst();
        }

        final java.util.Map<Long, Instant> deleted = new java.util.HashMap<>();

        public Optional<Original> original(long channelId, long messageId) {
            return entries.stream().filter(e -> !e.kind().equals("DELETE") && e.post().channelId() == channelId
                    && e.post().messageId() == messageId).findFirst()
                    .map(e -> new Original(e.post().eventId(), e.callId(), e.kind(), e.decision()));
        }

        public void markDeleted(long eventId, Instant at) {
            deleted.putIfAbsent(eventId, at);
        }

        private static boolean isCall(Entry e) {
            return e.kind().equals("CALL") || e.kind().equals("REFUSED");
        }

        Entry last() {
            return entries.get(entries.size() - 1);
        }
    }

    static ContractList contracts() {
        return new ContractList(SampleContracts.TODAY, List.of(
                c("82700", "2026-12-31", "S82700"), c("82500", "2026-12-31", "S82500"), c("82400", "2026-12-31", "S82400")));
    }

    private static Contract c(String strike, String expiry, String symbol) {
        return new Contract("SENSEX", new BigDecimal(strike), OptionType.PE, LocalDate.parse(expiry), 20, "BFO",
                symbol.substring(1), symbol);
    }

    @BeforeEach
    void setUp() {
        // The owner's account: SMALL, 15,000, 1 lot, 1 trade at a time, 3 a day, risk 2,100.
        Settings settings = Settings.builder().build();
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
        engine = new TradingEngine(settings, feed, store, (text, id) -> sent.add(text), clock, contracts());
        engine.start();
        channel = new ChannelHandler(engine, (text, id) -> sent.add(text), log);
    }

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private ChannelPost post(long messageId, Long replyTo, String text) {
        ChannelPost p = new ChannelPost(nextEvent++, CHANNEL, messageId, replyTo, "NEW", text, now);
        channel.onPost(p);
        return p;
    }

    @Test
    void aCallIsSavedWithWhatWasUnderstoodAndTheDecision() {
        post(12150, null, ChannelFormatsTest.POST_1);
        PostLog.Entry e = log.last();
        assertEquals("CALL", e.kind());
        assertEquals(Tag.NORMAL, e.tag());
        assertEquals("SENSEX 82700 PE, nearest expiry · buy 160 ++ (at or above) · SL 100 · targets 180 / 200", e.understood());
        assertEquals("ACCEPTED", e.decision());
        assertTrue(e.reason().contains("from ₹160.00 to ₹163.20"), e.reason());
        assertNotNull(e.callId());
        TradeCall call = store.saved.get(0);
        assertEquals(List.of(bd("180"), bd("200")), call.targets);
        assertEquals(Tag.NORMAL, call.tag);
    }

    @Test
    void updatesAreClaimsLinkedToTheirCallWithoutAlertsOrTrades() {
        ChannelPost call = post(12150, null, ChannelFormatsTest.POST_1);
        int alerts = sent.size();
        post(12151, 12150L, "Active 👍");
        post(12152, 12150L, "175");
        post(12153, 12150L, "160 to 260\nAll tg done 👍\nBook your proffit and enjoy ✅🤑");
        post(12154, 12150L, "Sl hit ✅");
        assertEquals(alerts, sent.size(), "no Telegram alert for updates: " + sent);
        List<PostLog.Entry> updates = log.entries.subList(1, 5);
        assertTrue(updates.stream().allMatch(e -> e.kind().equals("UPDATE") && e.linkedEvent() == call.eventId()));
        assertEquals("160 to 260, all targets done, book profit", updates.get(2).claim().summary());
        assertTrue(updates.get(3).claim().slHit());
        assertEquals(TradeCall.Status.WAITING, store.saved.get(0).status, "the claim of an SL hit sells nothing");
    }

    @Test
    void withoutAReplyAnUpdateLinksOnlyWhenOneCallWasPostedThatDay() {
        ChannelPost first = post(1, null, ChannelFormatsTest.POST_1);
        post(2, null, "First tg done 👍");
        assertEquals(first.eventId(), log.last().linkedEvent());
        post(3, null, ChannelFormatsTest.POST_2);
        post(4, null, "110 to 140 ❤️❤️");
        assertNull(log.last().linkedEvent(), "two calls today: not clear which");
        assertEquals("not clear which call it is about", log.last().reason());
        post(5, 99L, "Sl hit ✅");
        assertNull(log.last().linkedEvent(), "a reply to a post that is not a call");
    }

    @Test
    void refusedAndIgnoredPostsAreSavedWithTheReason() {
        post(1, null, ChannelFormatsTest.POST_4);
        PostLog.Entry commodity = log.last();
        assertEquals("REFUSED", commodity.kind());
        assertEquals("CRUDEOIL 7600 PE", commodity.understood());
        assertTrue(commodity.reason().contains("commodity"));
        post(2, null, "Good Morning Family ⚜️💛");
        assertEquals("IGNORED", log.last().kind());
        post(3, null, "Sensex 82700 pe\nBuy 160\nSl 100");
        assertEquals("WAITING FOR PARTS", log.last().decision()); // its targets may come in the next posts
        assertEquals("waiting for the targets (60 seconds)", log.last().reason());
    }

    @Test
    void plusPlusBuysUpTo2PercentHigherAndARangeOnlyInsideIt() {
        post(1, null, ChannelFormatsTest.POST_1);
        market.put("S82700", bd("163.25"));
        engine.onPrices();
        assertNull(store.saved.get(0).main(), "163.25 is above 160 + 2%");
        market.put("S82700", bd("159.95"));
        engine.onPrices();
        assertNull(store.saved.get(0).main(), "never below 160");
        market.put("S82700", bd("163.20"));
        engine.onPrices();
        assertEquals(0, bd("163.20").compareTo(store.saved.get(0).main().buyPrice));
        engine.exit("SENSEX");

        post(2, null, ChannelFormatsTest.POST_3);
        TradeCall range = store.saved.get(1);
        assertEquals(Tag.RISKY, range.tag);
        assertEquals(0, bd("180").compareTo(range.entryHigh));
        market.put("S82400", bd("169.95"));
        engine.onPrices();
        market.put("S82400", bd("180.05"));
        engine.onPrices();
        assertNull(range.main(), "outside 170 - 180");
        market.put("S82400", bd("180"));
        engine.onPrices();
        assertEquals(0, bd("180").compareTo(range.main().buyPrice));
    }
}
