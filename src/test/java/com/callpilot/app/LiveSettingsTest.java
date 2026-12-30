package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.app.angel.AngelCredentials;
import com.callpilot.core.ExitRule;
import com.callpilot.core.Settings;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class LiveSettingsTest {
    private static CallPilotProperties props(String feed, boolean enforce, String squareOff) {
        return props(null, feed, enforce, squareOff);
    }

    private static CallPilotProperties props(CallPilotProperties.Account account, String feed, boolean enforce,
                                             String squareOff) {
        BigDecimal one = BigDecimal.ONE;
        return new CallPilotProperties(account, one, one, one, 30, 60, ExitRule.T1, enforce, "09:15", "15:00",
                squareOff, List.of("2026-12-25"), 0.15, null, null, feed, null);
    }

    private static CallPilotProperties.Account account(Boolean fullEnabled) {
        return new CallPilotProperties.Account(null, null, null, null, null, null, null, null, null, null, fullEnabled, null, null);
    }

    @Test
    void anEmptyAccountSectionGivesTheOwnersRules() {
        Settings s = props(account(false), null, false, "15:10").toSettings();
        assertEquals("SMALL", s.accountName());
        assertEquals(0, new BigDecimal("15000").compareTo(s.capital()));
        assertEquals(0, new BigDecimal("10500").compareTo(s.floor()));
        assertEquals(1, s.lotsPerTrade());
        assertEquals(1, s.maxOpenTrades());
        assertEquals(3, s.maxTradesPerDay());
        assertEquals(0, new BigDecimal("2100").compareTo(s.maxRiskPerTrade()));
        assertEquals(0, new BigDecimal("2100").compareTo(s.maxDailyLoss()));
        assertEquals(java.util.Set.of(com.callpilot.core.Tag.NORMAL, com.callpilot.core.Tag.RISKY), s.tradeTags());
        assertFalse(s.tradeStocks());
    }

    @Test
    void fullCannotBeTurnedOn() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> props(account(true), null, false, "15:10").toSettings());
        assertTrue(e.getMessage().contains("FULL account is not built"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Settings.builder()
                .tradeTags(java.util.Set.of(com.callpilot.core.Tag.BTST)).build());
    }

    @Test
    void simulatedIsTheDefault() {
        assertFalse(props(null, false, "15:10").live());
        assertFalse(props("", false, "15:10").live());
        Settings s = props(null, false, "15:20").toSettings();
        assertFalse(s.enforceMarketHours());
        assertEquals(LocalTime.of(15, 20), s.squareOff());
    }

    @Test
    void liveAlwaysEnforcesMarketHoursHolidaysAndThe1510Close() {
        Settings s = props("angelone", false, "15:20").toSettings();
        assertTrue(s.enforceMarketHours());
        assertEquals(LocalTime.of(15, 10), s.squareOff());
        assertTrue(s.holidays().contains(java.time.LocalDate.of(2026, 12, 25)));
        assertEquals(LocalTime.of(15, 5), props("ANGELONE", false, "15:05").toSettings().squareOff());
    }

    @Test
    void anUnknownFeedStopsTheStart() {
        assertThrows(IllegalStateException.class, () -> props("random", false, "15:10").live());
    }

    @Test
    void liveNeedsAllFourValuesAndNamesTheMissingOnes() {
        AngelCredentials.Missing e = assertThrows(AngelCredentials.Missing.class, () -> AngelCredentials.from(Map.<String, String>of()::get));
        assertTrue(e.getMessage().contains("ANGEL_API_KEY, ANGEL_CLIENT_CODE, ANGEL_PIN, ANGEL_TOTP_SECRET"), e.getMessage());
    }

    @Test
    void theEngineRunsOffTheCallersThreadAndMergesUpdates() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        AtomicReference<String> thread = new AtomicReference<>();
        EngineRunner runner = new EngineRunner(() -> {
            thread.set(Thread.currentThread().getName());
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            runs.incrementAndGet();
        });
        for (int i = 0; i < 1000; i++) {
            runner.run(); // returns at once although the engine is busy
        }
        release.countDown();
        long until = System.currentTimeMillis() + 5000;
        while (runs.get() < 1 && System.currentTimeMillis() < until) {
            Thread.sleep(10);
        }
        Thread.sleep(100); // room for one more run, if an update came while the first was waiting
        assertEquals("engine-prices", thread.get());
        assertTrue(runs.get() >= 1 && runs.get() <= 2, "1000 updates merged into " + runs.get() + " runs");
        runner.close();
    }
}
