package com.callpilot.app.angel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ContractList;
import com.callpilot.core.Instrument;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** No private value may appear in a log, a Telegram message, a saved file or an error, even when the server echoes it. */
class SecretsMaskingTest {
    private static final List<String> SECRETS = List.of(AngelTestKit.API_KEY, AngelTestKit.CLIENT, AngelTestKit.PIN,
            AngelTestKit.TOTP_SECRET, AngelTestKit.JWT, AngelTestKit.FEED_TOKEN, AngelTestKit.REFRESH);

    @TempDir
    Path dir;

    private final List<String> logs = new ArrayList<>();
    private final Handler capture = new Handler() {
        @Override
        public void publish(LogRecord r) {
            logs.add(r.getLevel() + " " + r.getLoggerName() + " " + r.getMessage()
                    + (r.getThrown() == null ? "" : " " + r.getThrown()));
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    };
    private final AngelTestKit kit = new AngelTestKit();

    @BeforeEach
    void listen() {
        Logger.getLogger("").addHandler(capture);
        Logger.getLogger("").setLevel(Level.ALL);
    }

    @AfterEach
    void stop() {
        Logger.getLogger("").removeHandler(capture);
        Logger.getLogger("").setLevel(Level.INFO);
    }

    private void assertNoSecrets(String where, List<String> texts) {
        for (String t : texts) {
            for (String s : SECRETS) {
                assertFalse(t.contains(s), where + " shows a private value: " + t);
            }
        }
    }

    @Test
    void refusedLoginsNetworkErrorsAndTheBlockFileAreMasked() throws Exception {
        kit.server.next(AngelEndpoints.LOGIN, r -> {
            throw new IOException("connect failed for " + AngelTestKit.CLIENT + " with pin " + AngelTestKit.PIN);
        });
        kit.server.always(AngelEndpoints.LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_REFUSED));
        LoginManager m = kit.logins(dir.resolve("block.txt"));
        for (int i = 0; i < 120; i++) {
            m.tick();
            kit.clock.plusSeconds(1);
        }
        assertTrue(m.isBlocked());
        assertFalse(logs.isEmpty());
        assertNoSecrets("log", logs);
        assertNoSecrets("Telegram", kit.told);
        assertNoSecrets("block file", List.of(Files.readString(dir.resolve("block.txt"))));
        assertTrue(kit.told.get(0).contains("Invalid totp for *** pin ***"), kit.told.get(0));
    }

    @Test
    void noRequestBodyOrHeaderIsEverLogged() {
        kit.server.always(AngelEndpoints.LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        LoginManager m = kit.logins(dir.resolve("block.txt"));
        m.tick();
        assertTrue(m.session().isPresent());
        String all = String.join("\n", logs);
        assertFalse(all.contains("X-PrivateKey") || all.contains("\"password\"") || all.contains("jwtToken"), all);
        assertNoSecrets("log", logs);
        assertTrue(logs.stream().anyMatch(l -> l.contains("Logged in to Angel One (client ****34)")), all);
    }

    @Test
    void streamErrorsAreMasked() {
        kit.server.always(AngelEndpoints.LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        LoginManager m = kit.logins(dir.resolve("block.txt"));
        m.tick();
        AngelTestKit.FakeConnector connector = new AngelTestKit.FakeConnector();
        AngelOnePriceFeed feed = new AngelOnePriceFeed(connector, URI.create("wss://fake.angel.test/s"), kit.credentials,
                m, new QuoteClient(kit.http, AngelTestKit.IST), new ContractList(LocalDate.of(2026, 12, 28), List.of()),
                kit.clock);
        feed.watch(new Instrument("X", "NFO", "1", null), BigDecimal.ONE);
        feed.maintain();
        connector.last().open();
        connector.last().listener.onText("{\"errorCode\":\"E1002\",\"errorMessage\":\"bad feed token " + AngelTestKit.FEED_TOKEN + "\"}");
        connector.last().listener.onClosed("refused " + AngelTestKit.JWT + " for " + AngelTestKit.CLIENT, false);
        assertTrue(logs.stream().anyMatch(l -> l.contains("bad feed token ***")), String.join("\n", logs));
        assertNoSecrets("log", logs);
    }

    @Test
    void missingValuesAreNamedNeverShown() {
        AngelCredentials.Missing e = assertThrows(AngelCredentials.Missing.class, () -> AngelCredentials.from(
                Map.of("ANGEL_API_KEY", AngelTestKit.API_KEY, "ANGEL_CLIENT_CODE", AngelTestKit.CLIENT, "ANGEL_PIN", " ")::get));
        assertTrue(e.getMessage().contains("ANGEL_PIN, ANGEL_TOTP_SECRET"), e.getMessage());
        assertTrue(e.getMessage().contains("does not fall back to simulated prices"));
        assertNoSecrets("error", List.of(e.getMessage()));
        assertEquals("AngelCredentials[client ****34]", kit.credentials.toString());
        assertTrue(new AngelSession(AngelTestKit.JWT, AngelTestKit.FEED_TOKEN, kit.clock.instant()).toString()
                .startsWith("AngelSession[created"));
    }

    @Test
    void eachTotpCodeIsMaskedToo() {
        kit.server.always(AngelEndpoints.LOGIN, r -> AngelTestKit.ok(AngelTestKit.LOGIN_OK));
        kit.logins(dir.resolve("block.txt")).tick();
        String code = Totp.code(AngelTestKit.TOTP_SECRET, kit.clock.instant().getEpochSecond());
        assertEquals("***", Secrets.mask(code));
    }
}
