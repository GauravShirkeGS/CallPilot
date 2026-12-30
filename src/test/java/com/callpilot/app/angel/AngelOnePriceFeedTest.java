package com.callpilot.app.angel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ContractList;
import com.callpilot.core.Instrument;
import com.callpilot.core.Stock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The live feed against a fake WebSocket and a fake Angel One server. */
class AngelOnePriceFeedTest {
    private static final String NIFTY_PE = "NIFTY29DEC2626000PE";
    private static final String SENSEX_CE = "SENSEX26DEC82000CE";
    private static final DateTimeFormatter TRADE_TIME = DateTimeFormatter.ofPattern("dd-MMM-uuuu HH:mm:ss", Locale.ENGLISH);

    @TempDir
    Path dir;

    private final AngelTestKit kit = new AngelTestKit();
    private final AngelTestKit.FakeConnector connector = new AngelTestKit.FakeConnector();
    private final AtomicInteger updates = new AtomicInteger();
    private LoginManager logins;
    private AngelOnePriceFeed feed;

    @BeforeEach
    void setUp() {
        kit.server.always(AngelEndpoints.LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        logins = kit.logins(dir.resolve("block.txt"));
        logins.tick();
        ContractList book = new ContractList(LocalDate.of(2026, 12, 28), List.of(),
                List.of(new Stock("TATASTEEL", "NSE", "3499", "TATASTEEL-EQ", new BigDecimal("0.01"))));
        feed = new AngelOnePriceFeed(connector, URI.create("wss://fake.angel.test/smart-stream"), kit.credentials,
                logins, new QuoteClient(kit.http, AngelTestKit.IST), book, kit.clock);
        feed.onUpdate(updates::incrementAndGet);
        feed.watch(new Instrument(NIFTY_PE, "NFO", "2002", new BigDecimal("0.05")), new BigDecimal("195"));
        feed.watch(new Instrument(SENSEX_CE, "BFO", "1001", new BigDecimal("0.05")), new BigDecimal("420"));
        feed.watch("TATASTEEL", new BigDecimal("150"));
    }

    private AngelTestKit.FakeConnection connect() {
        feed.maintain();
        AngelTestKit.FakeConnection c = connector.last();
        c.open();
        return c;
    }

    private long nowMillis() {
        return kit.clock.instant().toEpochMilli();
    }

    /** exchange type to tokens, from every subscribe message sent on the connection. */
    private static Map<Integer, List<String>> subscribed(AngelTestKit.FakeConnection c) throws Exception {
        Map<Integer, List<String>> out = new HashMap<>();
        for (String text : c.sent) {
            if (text.equals("ping")) {
                continue;
            }
            JsonNode j = new ObjectMapper().readTree(text);
            assertEquals(1, j.path("action").asInt());
            assertEquals(1, j.path("params").path("mode").asInt(), "last traded price mode");
            assertEquals(10, j.path("correlationID").asText().length());
            for (JsonNode t : j.path("params").path("tokenList")) {
                for (JsonNode token : t.path("tokens")) {
                    out.computeIfAbsent(t.path("exchangeType").asInt(), k -> new ArrayList<>()).add(token.asText());
                }
            }
        }
        return out;
    }

    @Test
    void subscribesTheExactContractsNeverTheIndex() throws Exception {
        AngelTestKit.FakeConnection c = connect();
        assertEquals(AngelTestKit.JWT, c.headers.get("Authorization"));
        assertEquals(AngelTestKit.API_KEY, c.headers.get("x-api-key"));
        assertEquals(AngelTestKit.CLIENT, c.headers.get("x-client-code"));
        assertEquals(AngelTestKit.FEED_TOKEN, c.headers.get("x-feed-token"));
        Map<Integer, List<String>> subs = subscribed(c);
        assertEquals(List.of("2002"), subs.get(2), "NIFTY option on NSE F&O");
        assertEquals(List.of("1001"), subs.get(4), "SENSEX option on BSE F&O");
        assertEquals(List.of("3499"), subs.get(1), "stock on NSE");
        assertFalse(subs.containsKey(3), "no BSE cash, so no SENSEX index");
        assertFalse(String.join("", c.sent).contains("99926000") || String.join("", c.sent).contains("99919000"));
    }

    @Test
    void anUnknownStockIsNotSubscribed() throws Exception {
        feed.watch("NOSUCHSTOCK", new BigDecimal("10"));
        AngelTestKit.FakeConnection c = connect();
        assertEquals(3, subscribed(c).values().stream().mapToInt(List::size).sum());
        assertTrue(feed.latest("NOSUCHSTOCK").isEmpty());
    }

    @Test
    void pricesComeInPaiseAndRunTheEngine() {
        AngelTestKit.FakeConnection c = connect();
        c.price(2, "2002", nowMillis(), 19_535);
        c.price(4, "1001", nowMillis(), 42_005);
        assertEquals(Optional.of(new BigDecimal("195.35")), feed.latest(NIFTY_PE));
        assertEquals(Optional.of(new BigDecimal("420.05")), feed.latest(SENSEX_CE));
        assertEquals(Optional.of(new BigDecimal("195.35")), feed.entryPrice(NIFTY_PE));
        assertEquals(2, updates.get());
    }

    @Test
    void noPriceAfter30SecondsWithoutUpdatesOrWhenDisconnected() {
        AngelTestKit.FakeConnection c = connect();
        c.price(2, "2002", nowMillis(), 19_535);
        kit.clock.plusSeconds(30);
        assertTrue(feed.latest(NIFTY_PE).isPresent());
        kit.clock.plusSeconds(1);
        assertTrue(feed.latest(NIFTY_PE).isEmpty());
        assertTrue(feed.entryPrice(NIFTY_PE).isEmpty());
        assertTrue(feed.exitPrice(NIFTY_PE).isEmpty());
        c.price(2, "2002", nowMillis(), 19_600);
        assertEquals(Optional.of(new BigDecimal("196.00")), feed.latest(NIFTY_PE));
        c.serverCloses(false);
        assertTrue(feed.latest(NIFTY_PE).isEmpty(), "never a price while disconnected");
    }

    @Test
    void olderPricesNeverReplaceNewerOnes() {
        AngelTestKit.FakeConnection c = connect();
        long t = nowMillis();
        c.price(2, "2002", t, 20_000);
        c.price(2, "2002", t - 1000, 19_000);
        assertEquals(Optional.of(new BigDecimal("200.00")), feed.latest(NIFTY_PE));
    }

    @Test
    void reconnectsWithGrowingDelaysAndSubscribesAgain() throws Exception {
        AngelTestKit.FakeConnection first = connect();
        first.serverCloses(false);
        List<Long> delays = new ArrayList<>();
        long since = 0;
        for (int s = 1; s <= 120 && delays.size() < 6; s++) {
            kit.clock.plusSeconds(1);
            int before = connector.opened.size();
            feed.maintain();
            if (connector.opened.size() > before) {
                delays.add(s - since);
                since = s;
                if (delays.size() < 6) {
                    connector.last().serverCloses(false); // fails again
                }
            }
        }
        assertEquals(List.of(1L, 2L, 5L, 10L, 30L, 30L), delays);
        AngelTestKit.FakeConnection again = connector.last();
        again.open();
        Map<Integer, List<String>> subs = subscribed(again);
        assertEquals(List.of("2002"), subs.get(2));
        assertEquals(List.of("1001"), subs.get(4));
        assertEquals(List.of("3499"), subs.get(1));
        // After a good connection the delays start from 1 second again.
        again.serverCloses(false);
        kit.clock.plusSeconds(1);
        feed.maintain();
        assertEquals(8, connector.opened.size());
    }

    @Test
    void sendsAHeartbeatAndReconnectsWhenTheLineGoesSilent() {
        AngelTestKit.FakeConnection c = connect();
        kit.clock.plusSeconds(25);
        feed.maintain();
        assertTrue(c.sent.contains("ping"));
        c.listener.onText("pong");
        kit.clock.plusSeconds(60);
        feed.maintain();
        assertFalse(c.closed, "a pong 60 seconds ago keeps it alive");
        kit.clock.plusSeconds(11);
        feed.maintain();
        assertTrue(c.closed, "nothing for 71 seconds");
        kit.clock.plusSeconds(1);
        feed.maintain();
        assertEquals(2, connector.opened.size());
    }

    @Test
    void aRefusedSessionLogsInAgain() {
        AngelTestKit.FakeConnection c = connect();
        c.serverCloses(true);
        assertTrue(logins.session().isEmpty());
    }

    @Test
    void aQuietContractUsesTheQuoteButAnOldTradeIsNeverFresh() {
        String fiveMinutesAgo = TRADE_TIME.format(kit.clock.instant().minus(Duration.ofMinutes(5)).atZone(AngelTestKit.IST));
        kit.server.always(AngelEndpoints.QUOTE, r -> AngelTestKit.ok("""
                {"status":true,"message":"SUCCESS","errorcode":"","data":{"fetched":[
                 {"exchange":"NFO","symbolToken":"2002","ltp":195.35,"exchTradeTime":"%s",
                  "depth":{"buy":[{"price":194.9,"quantity":65}],"sell":[{"price":195.8,"quantity":65}]}}],"unfetched":[]}}"""
                .formatted(fiveMinutesAgo)));
        connect();
        feed.maintain();
        assertEquals(1, kit.server.count(AngelEndpoints.QUOTE));
        AngelTestKit.Request q = kit.server.requests.get(kit.server.requests.size() - 1);
        assertTrue(q.body().contains("\"mode\":\"FULL\"") && q.body().contains("2002"));
        assertEquals("Bearer " + AngelTestKit.JWT, q.headers().get("Authorization"));

        assertEquals(Optional.of(new BigDecimal("195.35")), feed.latest(NIFTY_PE));
        assertTrue(feed.entryPrice(NIFTY_PE).isEmpty(), "no new buy on a trade 5 minutes old");
        assertEquals(Optional.of(new BigDecimal("194.9")), feed.exitPrice(NIFTY_PE), "a sale uses the best bid");

        // Asked again only after 20 quiet seconds, and at most once a second.
        kit.clock.plusSeconds(1);
        feed.maintain();
        assertEquals(1, kit.server.count(AngelEndpoints.QUOTE));
        kit.clock.plusSeconds(20);
        feed.maintain();
        assertEquals(2, kit.server.count(AngelEndpoints.QUOTE));

        // A real trade on the stream is fresh again.
        connector.last().price(2, "2002", nowMillis(), 19_550);
        assertEquals(Optional.of(new BigDecimal("195.50")), feed.entryPrice(NIFTY_PE));
    }

    @Test
    void unwatchUnsubscribes() throws Exception {
        AngelTestKit.FakeConnection c = connect();
        feed.unwatch(NIFTY_PE);
        JsonNode last = new ObjectMapper().readTree(c.sent.get(c.sent.size() - 1));
        assertEquals(0, last.path("action").asInt());
        assertEquals("2002", last.path("params").path("tokenList").get(0).path("tokens").get(0).asText());
    }
}
