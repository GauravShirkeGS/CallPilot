package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Health (owner, 28 Dec 2026): warn after 2 minutes of failure in market hours, once per problem, and again when it
 * recovers; "CallPilot is ready" at 9:10 on trading days; open trades marked UNRELIABLE when prices or the app were
 * down.
 */
class HealthMonitorTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private Instant now = at(2026, 12, 29, 9, 20, 0);
    private final List<String> sent = new ArrayList<>();
    private final List<String> unreliable = new ArrayList<>();
    private String pricesProblem;
    private String readerProblem;
    private LocalDate readyDay;

    private static Instant at(int y, int mo, int d, int h, int mi, int s) {
        return ZonedDateTime.of(y, mo, d, h, mi, s, 0, IST).toInstant();
    }

    private final Clock clock = new Clock() {
        public ZoneId getZone() { return IST; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now; }
    };

    private HealthMonitor monitor() {
        Settings settings = Settings.builder().holidays(Set.of(LocalDate.of(2026, 12, 25))).build();
        return new HealthMonitor(settings, clock, (text, id) -> sent.add(text), List.of(
                new HealthMonitor.Check(HealthMonitor.PRICES, () -> pricesProblem),
                new HealthMonitor.Check("Reader", () -> readerProblem),
                new HealthMonitor.Check("Broken", () -> { throw new IllegalStateException("boom"); })),
                new HealthMonitor.State() {
                    public LocalDate readyDay() { return readyDay; }
                    public void setReadyDay(LocalDate day) { readyDay = day; }
                }, unreliable::add);
    }

    private List<String> warnings() {
        return sent.stream().filter(s -> s.startsWith("WARNING") || s.startsWith("OK again")).toList();
    }

    @Test
    void warnsAfterTwoMinutesInMarketHoursOnceAndAgainWhenItRecovers() {
        readyDay = LocalDate.of(2026, 12, 29);
        HealthMonitor m = monitor();
        readerProblem = "The channel reader (reader.py) is not connected to Telegram";
        m.check();
        now = now.plusSeconds(110);
        m.check();
        assertEquals(List.of(), warnings().stream().filter(s -> s.contains("reader")).toList());
        now = now.plusSeconds(10);
        m.check();
        now = now.plusSeconds(60);
        m.check();
        assertEquals(List.of("WARNING: The channel reader (reader.py) is not connected to Telegram (since 09:20)"),
                warnings().stream().filter(s -> s.contains("reader") || s.contains("Reader")).toList());
        readerProblem = null;
        now = now.plusSeconds(10);
        m.check();
        assertTrue(sent.contains("OK again: Reader is working again (09:23)."), sent.toString());
        assertTrue(m.lines().contains("Reader: OK"));
        assertTrue(m.lines().stream().anyMatch(l -> l.startsWith("Broken: PROBLEM since") && l.contains("IllegalStateException")));
    }

    @Test
    void noWarningsOutsideMarketHoursOrOnHolidays() {
        readyDay = LocalDate.of(2026, 12, 29);
        now = at(2026, 12, 29, 16, 0, 0);
        HealthMonitor m = monitor();
        readerProblem = "reader down";
        m.check();
        now = now.plusSeconds(600);
        m.check();
        now = at(2026, 12, 25, 10, 0, 0); // a holiday
        m.check();
        now = now.plusSeconds(600);
        m.check();
        assertEquals(List.of(), warnings());
    }

    @Test
    void readyAtTenPastNineOncePerTradingDayOrExactlyWhatIsNotReady() {
        now = at(2026, 12, 29, 9, 9, 50);
        HealthMonitor m = monitor();
        m.check();
        assertEquals(List.of(), sent);
        now = at(2026, 12, 29, 9, 10, 0);
        pricesProblem = "Live prices from Angel One are not connected";
        m.check();
        assertEquals(List.of("CallPilot is NOT ready:\n- Live prices from Angel One are not connected\n"
                + "- Broken could not be checked (IllegalStateException)"), sent);
        now = now.plusSeconds(10);
        m.check();
        HealthMonitor afterRestart = monitor();
        afterRestart.check();
        assertEquals(1, sent.size()); // once a day, also after a restart
        now = at(2027, 1, 2, 9, 10, 0); // a Saturday
        m.check();
        assertEquals(1, sent.size());
    }

    @Test
    void theReadyMessageNamesWhatWasChecked() {
        HealthMonitor m = new HealthMonitor(Settings.builder().build(), clock, (t, id) -> sent.add(t),
                List.of(new HealthMonitor.Check("Prices", () -> null), new HealthMonitor.Check("Reader", () -> null)),
                new HealthMonitor.State() {
                    public LocalDate readyDay() { return null; }
                    public void setReadyDay(LocalDate day) {}
                }, unreliable::add);
        assertEquals("CallPilot is ready. Checked: Prices, Reader.", m.readyMessage());
    }

    @Test
    void pricesDownForTwoMinutesMarksOpenTradesOncePerOutage() {
        readyDay = LocalDate.of(2026, 12, 29);
        HealthMonitor m = monitor();
        pricesProblem = "Live prices from Angel One are not connected";
        m.check();
        now = now.plusSeconds(119);
        m.check();
        assertEquals(List.of(), unreliable);
        now = now.plusSeconds(1);
        m.check();
        now = now.plusSeconds(60);
        m.check();
        assertEquals(List.of("live prices were down from 09:20"), unreliable);
        pricesProblem = null;
        m.check();
        pricesProblem = "down again";
        m.check();
        now = now.plusSeconds(120);
        m.check();
        assertEquals(2, unreliable.size());
    }

    @Test
    void theAppOffForMoreThanTwoMinutesMarksOpenTrades() {
        HealthMonitor m = monitor();
        m.appStarted(now.minusSeconds(100));
        assertEquals(List.of(), unreliable);
        m.appStarted(null);
        assertEquals(List.of(), unreliable);
        m.appStarted(now.minusSeconds(600));
        assertEquals(List.of("the app was off from 09:10 to 09:20"), unreliable);
    }

    @Test
    void markingUnreliableChangesNothingAboutTheTradeAndOnlyCountsOpenMainTrades() {
        ZoneId ist = IST;
        Instant t = at(2026, 12, 28, 10, 0, 0);
        Map<String, BigDecimal> market = new HashMap<>();
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) {}
            public void unwatch(String s) {}
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            public boolean simulated() { return true; }
        };
        TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
        List<String> messages = new ArrayList<>();
        TradingEngine engine = new TradingEngine(Settings.builder().build(), feed, store, (text, id) -> messages.add(text),
                Clock.fixed(t, ist), ChannelHandlerTest.contracts());
        engine.start();
        ChannelHandler channel = new ChannelHandler(engine, (text, id) -> {}, new ChannelHandlerTest.MemoryLog());
        market.put("S82700", new BigDecimal("161"));
        channel.onPost(new ChannelPost(1, -100L, 1, null, "NEW", ChannelFormatsTest.POST_1, t));
        TradeCall call = store.saved.get(0);
        engine.markOpenUnreliable("live prices were down from 10:00");
        assertTrue(call.unreliable);
        assertTrue(messages.get(messages.size() - 1).startsWith("NOTE: SENSEX 82700 PE"), messages.toString());
        int count = messages.size();
        engine.markOpenUnreliable("again");
        assertEquals(count, messages.size()); // marked once
        market.put("S82700", new BigDecimal("180"));
        engine.onPrices();
        assertEquals(TradeCall.Status.CLOSED, call.status); // still sold at target 1 as usual
        assertTrue(engine.status().contains("Today after charges: ₹0.00"), engine.status()); // left out of results
    }
}
