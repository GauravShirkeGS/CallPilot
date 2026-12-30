package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * Calls split over several posts: a header with CALL or PUT, then the targets and the stop loss. Never bought before
 * the stop loss is known; refused when another call or an update comes in between, when a part is doubled or edited,
 * or when the parts do not all come within 60 seconds of the header.
 */
class SplitCallTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String BANKNIFTY = "📊BANKNIFTY 62800 PUT BUY ABOVE ₹130-140+";
    private Instant now = ZonedDateTime.of(2026, 12, 29, 13, 17, 12, 0, IST).toInstant();
    private final Map<String, BigDecimal> market = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private final TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
    private final SplitLog log = new SplitLog();
    private TradingEngine engine;
    private ChannelHandler channel;
    private long next = 12291;

    /** The posts log, with finish() replacing the header's decision as the database does. */
    static final class SplitLog extends ChannelHandlerTest.MemoryLog {
        final Map<Long, String[]> finished = new HashMap<>();

        @Override
        public void finish(long eventId, String kind, Tag tag, String understood, String decision, String reason,
                           java.util.UUID callId) {
            finished.put(eventId, new String[] {kind, decision, reason, understood, tag == null ? null : tag.name()});
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                if (e.post().eventId() == eventId) {
                    entries.set(i, new Entry(e.post(), kind, tag, understood, decision, reason, callId, e.linkedEvent(), e.claim()));
                }
            }
        }
    }

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Contract c(String name, String strike, OptionType type, String expiry, int lot, String symbol) {
        return new Contract(name, bd(strike), type, LocalDate.parse(expiry), lot, "NFO", symbol, symbol);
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
        // From Angel One's file of 29 Dec 2026: BANKNIFTY has monthly expiries only, lots of 30.
        ContractList contracts = new ContractList(LocalDate.of(2026, 12, 29), List.of(
                c("BANKNIFTY", "62800", OptionType.PE, "2027-01-25", 30, "BANKNIFTY25JAN2762800PE"),
                c("BANKNIFTY", "62800", OptionType.PE, "2026-12-29", 30, "BANKNIFTY29DEC2662800PE"),
                c("NIFTY", "25250", OptionType.PE, "2026-12-29", 65, "NIFTY29DEC2625250PE"),
                c("NIFTY", "25600", OptionType.CE, "2026-12-29", 65, "NIFTY29DEC2625600CE")));
        engine = new TradingEngine(PaperRulesTest.paperRules(), feed, store, (text, id) -> sent.add(text), clock, contracts);
        engine.start();
        channel = new ChannelHandler(engine, (text, id) -> sent.add(text), log);
    }

    private long post(String text) {
        return post(text, null, "NEW");
    }

    private long post(String text, Long replyTo, String kind) {
        long id = kind.equals("EDIT") ? replyTo : next++;
        channel.onPost(new ChannelPost(id, -100L, id, kind.equals("EDIT") ? null : replyTo, kind, text, now));
        return id;
    }

    private String[] header(long id) {
        return log.finished.get(id);
    }

    // ---- The 7 saved examples, through the parser only (no trades) --------------------------------

    /** Reads the posts in order through the reader only, and returns the joined call or why it was given up. */
    static String joined(String... posts) {
        ChannelReader reader = new ChannelReader();
        Instant at = Instant.parse("2026-12-29T07:47:12Z");
        List<ChannelReader.Out> outs = new ArrayList<>();
        long id = 1;
        for (String text : posts) {
            outs.addAll(reader.onPost(new ChannelPost(id, -100L, id, null, "NEW", text, at)));
            id++;
        }
        for (ChannelReader.Out o : outs) {
            if (o instanceof ChannelReader.Out.Joined j) {
                return PostLog.describe(j.buy());
            }
            if (o instanceof ChannelReader.Out.GaveUp g) {
                return "refused: " + g.why();
            }
        }
        return "not joined";
    }

    @Test
    void theSevenSavedExamples() {
        assertEquals("BANKNIFTY 62800 PE, nearest expiry · buy 130 to 140 · SL 110 · targets 150 / 170 / 200",
                joined(BANKNIFTY, "TGT 150/170/200++", "SL 110"));
        assertEquals("SENSEX 83600 PE, nearest expiry · buy 55 to 60 · SL 40 · targets 70 / 80 / 100",
                joined("SENSEX 83600 PUT BUY ABOVE ₹55-60", "TGT 70/80/100++", "SL 40"));
        assertEquals("SENSEX 83200 PE, nearest expiry · buy 560 ++ (at or above) · SL 525 · targets 580 / 610 / 650",
                joined("SENSEX 83200 PUT BUY ABOVE ₹560+", "TGT 580/610/650++", "SL 525"));
        assertEquals("NIFTY 25600 PE, nearest expiry · buy 140 to 145 · SL 125 · targets 155 / 165 / 180",
                joined("NIFTY 25600 PUT BUY ABOVE ₹140-45+", "TGT 155/165/180++", "SL 125"));
        assertEquals("NIFTY 25600 CE, nearest expiry · buy 100 to 105 · SL 90 · targets 115 / 125 / 140",
                joined("💹NIFTY 25600 CALL BUY ABOVE ₹100-105+", "🎯 115/125/140++", "💀 90"));
        assertEquals("NIFTY 25550 CE, nearest expiry · buy 115 to 120 · SL 100 · targets 130 / 140 / 160",
                joined("💹NIFTY 25550 CALL BUY ABOVE ₹115-120+", "TGT 130/140/160++", "SL 100"));
        assertEquals("SENSEX 83000 PE, nearest expiry · buy 450 ++ (at or above) · SL 415 · targets 470 / 500 / 530",
                joined("💹SENSEX 83000 PUT BUY ABOVE ₹450+", "TGT 470/500/530++", "SL 415"));
    }

    @Test
    void notPartsOrHeaders() {
        assertNull(ChannelPostParser.piece("SL UPDATE 80"));
        assertEquals(0, bd("80").compareTo(Claim.parse("SL UPDATE 80").slUpdate()));
        assertNull(ChannelPostParser.piece("Sl hit"));
        assertNull(ChannelPostParser.piece("144"));
        assertTrue(new ChannelPostParser().parse("Nifty 25250 pe\nBuy - 65 ++\nTg - 75 / 90 ++\nSl 50")
                instanceof ChannelPostParser.Result.Call);
    }

    @Test
    void shorthandRangesOnlyWhenTheStopAndTarget1MakeThemClear() {
        String h = "NIFTY 25600 PUT BUY ABOVE ₹140-45+";
        assertTrue(joined(h, "TGT 145/160", "SL 125").startsWith("refused: the stop loss must be below"), // target 1 not above 145
                joined(h, "TGT 145/160", "SL 125"));
        assertTrue(joined(h, "TGT 155", "SL 140").startsWith("refused: the stop loss must be below"), // stop not below 140
                joined(h, "TGT 155", "SL 140"));
        assertEquals("NIFTY 25600 PE, nearest expiry · buy 140 to 145 · SL 125 · target 155", joined(h, "TGT 155", "SL 125"));
        // In one post a short range is never read.
        assertTrue(new ChannelPostParser().parse("NIFTY 25600 PE BUY ABOVE 140-45 TGT 155 SL 125")
                instanceof ChannelPostParser.Result.Refused);
    }

    private static String assertRefused(Runnable r) {
        try {
            r.run();
        } catch (CallPilotException e) {
            return e.getMessage();
        }
        throw new AssertionError("not refused");
    }

    // ---- Joining live -------------------------------------------------------------------------

    @Test
    void todaysBankniftyCallIsJoinedWithItsOwnLotSizeAndNearestMonthlyExpiry() {
        market.put("BANKNIFTY29DEC2662800PE", bd("135"));
        long h = post(BANKNIFTY);
        assertTrue(store.saved.isEmpty());
        assertEquals("WAITING FOR PARTS", log.last().decision());
        post("TGT 150/170/200++");
        assertTrue(store.saved.isEmpty()); // in the entry, but never bought before the stop loss
        post("SL 110");
        TradeCall call = store.saved.get(0);
        assertEquals("BANKNIFTY29DEC2662800PE", call.symbol);
        assertEquals(LocalDate.of(2026, 12, 29), call.contract.expiry());
        assertEquals(30, call.lotSize());
        // 1 lot risks (140 - 110) x 30 = 900, so 3 lots fit 3,000; the purse pays 15,000 / 4,200 = 3 lots.
        assertEquals(90, call.main().quantity);
        assertEquals("ACCEPTED", header(h)[1]);
        assertTrue(header(h)[3].endsWith("(joined from 3 posts)"), header(h)[3]);
        assertEquals("PART", log.entries.get(1).kind());
        assertEquals(h, log.entries.get(1).linkedEvent());
    }

    @Test
    void anotherCallInBetweenRefusesIt() {
        long h = post(BANKNIFTY);
        post("TGT 150/170/200++");
        post("Nifty 25250 pe\nBuy - 65 ++\nTg - 75 / 90 ++\nSl 50");
        assertEquals("REFUSED", header(h)[1]);
        assertTrue(header(h)[2].contains("another call came"), header(h)[2]);
        post("SL 110"); // no longer a part: refused as before
        assertTrue(store.saved.stream().noneMatch(c -> c.symbol.startsWith("BANKNIFTY")));
    }

    @Test
    void anUpdateInBetweenRefusesItButChatterDoesNot() {
        long h = post(BANKNIFTY);
        post("Boom boom 💥");
        post("TGT 150/170/200++");
        post("Active 👍");
        assertEquals("REFUSED", header(h)[1]);
        assertTrue(header(h)[2].contains("an update came"), header(h)[2]);
    }

    @Test
    void aSecondStopLossRefusesIt() {
        long h = post(BANKNIFTY);
        post("SL 110");
        post("SL 105");
        assertEquals("split call: the stop loss came twice", header(h)[2]);
        assertTrue(store.saved.isEmpty());
    }

    @Test
    void anEditedPartRefusesIt() {
        long h = post(BANKNIFTY);
        long t = post("TGT 150/170/200++");
        post("TGT 160/170/200++", t, "EDIT");
        assertEquals("split call: one of its posts was edited", header(h)[2]);
    }

    @Test
    void itGivesUp60SecondsAfterTheHeader() {
        long h = post(BANKNIFTY);
        post("TGT 150/170/200++");
        now = now.plusSeconds(61);
        post("SL 110");
        assertEquals("split call: the stop loss did not come within 60 seconds", header(h)[2]);
        assertTrue(store.saved.isEmpty());

        long h2 = post(BANKNIFTY);
        channel.expire(now.plusSeconds(61)); // with no more posts at all
        assertEquals("REFUSED", header(h2)[1]);
    }

    @Test
    void partsInAnyOrderAndAsReplies() {
        market.put("BANKNIFTY29DEC2662800PE", bd("135"));
        long h = post(BANKNIFTY);
        post("SL 110", h, "NEW");
        post("TGT 150/170/200++", h, "NEW");
        assertEquals("ACCEPTED", header(h)[1]);
    }

    @Test
    void aTagInAnyPartAppliesToTheJoinedCall() {
        long h = post(BANKNIFTY);
        post("TGT 150/170/200++");
        post("SL 110 RISKY");
        assertEquals("RISKY", header(h)[4]);
        assertEquals(Tag.RISKY, store.saved.get(0).tag);

        long b = post("BANKNIFTY 62800 PUT BUY ABOVE ₹130-140+ BTST");
        post("TGT 150/170/200++");
        post("SL 110");
        assertEquals("WATCH ONLY", header(b)[1]); // BTST is never traded
    }

    @Test
    void the21DecemberSequenceWithItsLaterSlUpdate() {
        long h = post("💹NIFTY 25600 CALL BUY ABOVE ₹100-105+");
        post("🎯 115/125/140++");
        now = now.plusSeconds(11);
        post("💀 90");
        assertEquals("ACCEPTED", header(h)[1]);
        now = now.plusSeconds(275);
        post("ON LEVEL ✅");
        now = now.plusSeconds(67);
        post("SL UPDATE 80"); // no reply: the only call of the day
        assertEquals(h, log.last().linkedEvent());
        assertEquals(0, bd("80").compareTo(store.saved.get(0).slUpdateTo));
        assertTrue(log.last().reason().contains("not followed (further away than the stop ₹90.00)"), log.last().reason());
    }

    @Test
    void slUpdateIsRecordedAndNeverFollowed() {
        market.put("BANKNIFTY29DEC2662800PE", bd("135"));
        long h = post(BANKNIFTY, null, "NEW");
        post("TGT 150/170/200++");
        post("SL 110");
        // Linked by reply to the (joined) call post.
        post("SL UPDATE 100", h, "NEW");
        TradeCall call = store.saved.get(0);
        assertEquals(0, bd("100").compareTo(call.slUpdateTo));
        assertEquals(0, bd("110").compareTo(call.main().stop)); // never moved
        assertTrue(log.last().reason().startsWith("SL UPDATE to ₹100.00 recorded, not followed (further away than the stop ₹110.00)"),
                log.last().reason());
        assertFalse(sent.stream().anyMatch(s -> s.contains("stop moved")));
    }
}
