package com.callpilot.app.angel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoginManagerTest {
    private static final String LOGIN = AngelEndpoints.LOGIN;

    @TempDir
    Path dir;

    private final AngelTestKit kit = new AngelTestKit();

    private Path blockFile() {
        return dir.resolve("angel-login-blocked.txt");
    }

    @Test
    void logsInOnAMarketDayAndSendsTheRequiredHeaders() {
        kit.server.always(LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        LoginManager m = kit.logins(blockFile());
        m.tick();
        assertTrue(m.session().isPresent());
        AngelTestKit.Request r = kit.server.requests.get(0);
        assertEquals(AngelTestKit.API_KEY, r.headers().get("X-PrivateKey"));
        assertEquals("USER", r.headers().get("X-UserType"));
        assertEquals("WEB", r.headers().get("X-SourceID"));
        assertTrue(r.headers().containsKey("X-ClientLocalIP") && r.headers().containsKey("X-ClientPublicIP")
                && r.headers().containsKey("X-MACAddress"));
        assertFalse(r.headers().containsKey("Authorization"), "the login request has no session yet");
        assertTrue(r.body().contains("\"clientcode\":\"" + AngelTestKit.CLIENT + "\""));
        assertTrue(r.body().matches(".*\"totp\":\"\\d{6}\".*"));
    }

    @Test
    void twoRefusedLoginsStopLoginsSaveTheStopAndTellMeOnce() throws Exception {
        kit.server.always(LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_REFUSED));
        LoginManager m = kit.logins(blockFile());
        m.tick();
        assertEquals(1, kit.server.count(LOGIN));
        assertFalse(Files.exists(blockFile()));

        // The second try waits for a new TOTP code: not before the next 30-second step.
        kit.clock.plusSeconds(1);
        m.tick();
        assertEquals(1, kit.server.count(LOGIN));
        kit.clock.plusSeconds(Totp.secondsToNextStep(kit.clock.instant().getEpochSecond()) + 2);
        m.tick();
        assertEquals(2, kit.server.count(LOGIN));
        assertTrue(Files.exists(blockFile()));
        assertEquals(1, kit.told.size());
        assertTrue(kit.told.get(0).contains("STOPPED after two refused logins"));

        // Never a third try, also not after a restart.
        for (int i = 0; i < 20; i++) {
            kit.clock.plusSeconds(60);
            m.tick();
        }
        LoginManager restarted = kit.logins(blockFile());
        restarted.tick();
        restarted.tick();
        assertEquals(2, kit.server.count(LOGIN));
        assertTrue(restarted.session().isEmpty());
    }

    @Test
    void networkErrorsTimeoutsAndServerErrorsAreRetriedAndNeverCounted() {
        kit.server.next(LOGIN, r -> { throw new IOException("connection reset"); });
        kit.server.next(LOGIN, r -> { throw new HttpTimeoutException("request timed out"); });
        kit.server.next(LOGIN, r -> new AngelHttp.Response(503, "Service Unavailable"));
        kit.server.next(LOGIN, r -> new AngelHttp.Response(403, "Access denied"));
        kit.server.next(LOGIN, r -> AngelTestKit.ok("{\"status\":false,\"message\":\"Something Went Wrong\",\"errorcode\":\"AB1004\"}"));
        kit.server.always(LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        LoginManager m = kit.logins(blockFile());
        List<Long> waits = new ArrayList<>();
        long before = 0;
        m.tick();
        for (int i = 0; i < 400 && m.session().isEmpty(); i++) {
            kit.clock.plusSeconds(1);
            long count = kit.server.count(LOGIN);
            m.tick();
            if (kit.server.count(LOGIN) > count) {
                waits.add((long) i + 1 - before);
                before = i + 1;
            }
        }
        assertTrue(m.session().isPresent());
        assertEquals(List.of(5L, 15L, 30L, 60L, 120L), waits, "growing delays");
        assertFalse(Files.exists(blockFile()));
        assertTrue(kit.told.isEmpty());
    }

    @Test
    void aManualResetAllowsLoginsAgain() {
        new LoginBlock(blockFile()).block("refused", kit.clock.instant());
        kit.server.always(LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        LoginManager m = kit.logins(blockFile());
        m.tick();
        assertEquals(0, kit.server.count(LOGIN));
        assertEquals(1, kit.told.size(), "told once that logins are stopped");
        new LoginBlock(blockFile()).reset();
        m.tick();
        assertTrue(m.session().isPresent());
    }

    @Test
    void logsInOnlyOnMarketDaysFrom0845AndLogsOutAt1600() {
        kit.server.always(LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        kit.server.always(AngelEndpoints.LOGOUT, r -> AngelTestKit.ok("{\"status\":true}"));
        LoginManager m = kit.logins(blockFile());
        kit.clock.now = ZonedDateTime.of(2026, 12, 27, 10, 0, 0, 0, AngelTestKit.IST).toInstant(); // Sunday
        m.tick();
        kit.clock.now = ZonedDateTime.of(2026, 12, 28, 8, 30, 0, 0, AngelTestKit.IST).toInstant();
        m.tick();
        assertEquals(0, kit.server.count(LOGIN));
        kit.clock.now = ZonedDateTime.of(2026, 12, 28, 8, 45, 0, 0, AngelTestKit.IST).toInstant();
        m.tick();
        assertTrue(m.session().isPresent());
        kit.clock.now = ZonedDateTime.of(2026, 12, 28, 16, 0, 0, 0, AngelTestKit.IST).toInstant();
        m.tick();
        assertTrue(m.session().isEmpty());
        assertEquals(1, kit.server.count(AngelEndpoints.LOGOUT));
        assertTrue(kit.server.requests.get(1).headers().get("Authorization").startsWith("Bearer "));
        // Next morning: a new login, not yesterday's session.
        kit.clock.now = ZonedDateTime.of(2026, 12, 29, 9, 0, 0, 0, AngelTestKit.IST).toInstant();
        m.tick();
        assertEquals(2, kit.server.count(LOGIN));
    }

    @Test
    void aRefusedSessionLogsInAgainAtMostOnceAMinute() {
        kit.server.always(LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        LoginManager m = kit.logins(blockFile());
        m.tick();
        m.invalidate("stream refused");
        assertTrue(m.session().isEmpty());
        kit.clock.plusSeconds(30);
        m.tick();
        assertEquals(1, kit.server.count(LOGIN));
        kit.clock.plusSeconds(30);
        m.tick();
        assertEquals(2, kit.server.count(LOGIN));
        assertTrue(m.session().isPresent());
    }
}
