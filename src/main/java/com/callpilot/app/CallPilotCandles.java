package com.callpilot.app;

import com.callpilot.app.angel.AngelCredentials;
import com.callpilot.app.angel.AngelEndpoints;
import com.callpilot.app.angel.AngelHttp;
import com.callpilot.app.angel.AngelLogin;
import com.callpilot.app.angel.CandleClient;
import com.callpilot.app.angel.LoginBlock;
import com.callpilot.app.angel.LoginManager;
import com.callpilot.app.angel.Secrets;
import com.callpilot.core.CandleReplay;
import com.callpilot.core.ChannelPost;
import com.callpilot.core.ChannelReader;
import com.callpilot.core.Command;
import com.callpilot.core.Contract;
import com.callpilot.core.ExitRule;
import com.callpilot.core.Settings;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Read-only command the owner runs from STS (owner, 30 Dec 2026): fetches Angel One's 1-minute candles for the two
 * calls missed on 30 Dec 2026 (SENSEX 82400 CE posted 09:19:08 in three posts, SENSEX 82600 CE posted 09:33:09) and
 * replays T1, OWN_SL_1, LOCK and SAFE_LOCK on them, 1 lot. APPROXIMATE, FROM CANDLES: nothing is written to the
 * database and nothing touches the account. No orders. It logs in, reads candles, logs out. Run it while CallPilot is
 * stopped, by 31 Dec 2026 (the contracts expire that day and then leave Angel One's instrument file).
 * Writes the candles and the report to data/candles/.
 */
public final class CallPilotCandles {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String INSTRUMENT_URL =
            "https://margincalculator.angelbroking.com/OpenAPI_File/files/OpenAPIScripMaster.json";
    static final LocalDate DAY = LocalDate.of(2026, 12, 30);

    /** A missed call: its posts as saved (one, or several for a split call) and the first post's time. */
    record Missed(String name, Instant posted, List<String> posts) {}

    static final List<Missed> MISSED = List.of(
            new Missed("SENSEX 82400 CE, posted 09:19:08 (split over 3 posts)", Instant.parse("2026-12-30T03:49:08Z"),
                    List.of("📊 SENSEX 82400 CALL BUY ABOVE ₹470+", "TGT 490/530/570++", "SL 435")),
            new Missed("SENSEX 82600 CE, posted 09:33:09", Instant.parse("2026-12-30T04:03:09Z"),
                    List.of("Sensex - 82600 ce\n\nBuy - 420 ++\n\nTg 450 470 ++\n\nSl 380")));

    static final List<ExitRule> RULES = List.of(ExitRule.T1, ExitRule.OWN_SL_1, ExitRule.LOCK, ExitRule.SAFE_LOCK);

    private CallPilotCandles() {
    }

    public static void main(String[] args) throws Exception {
        System.exit(run());
    }

    /** The call the reader understands from the saved posts, read exactly as live. */
    static Command.Buy read(Missed m) {
        ChannelReader reader = new ChannelReader();
        long id = 1;
        for (String text : m.posts()) {
            for (ChannelReader.Out o : reader.onPost(new ChannelPost(id, -1, id, null, "NEW", text, m.posted()))) {
                if (o instanceof ChannelReader.Out.Joined j) {
                    return j.buy();
                }
                if (o instanceof ChannelReader.Out.Read r && r.result() instanceof com.callpilot.core.ChannelPostParser.Result.Call c) {
                    return c.buy();
                }
            }
            id++;
        }
        throw new IllegalStateException("not understood: " + m.name());
    }

    static int run() throws Exception {
        Clock clock = Clock.system(IST);
        AngelContractBook book = new AngelContractBook(INSTRUMENT_URL, Path.of("data"), clock, Set.of(), (text, id) -> say(text));
        book.refresh();
        AngelCredentials credentials;
        try {
            credentials = AngelCredentials.from(System::getenv);
        } catch (AngelCredentials.Missing e) {
            say(e.getMessage());
            return 1;
        }
        AngelHttp http = new AngelHttp(AngelEndpoints.DEFAULT_API, AngelHttp.jdk(), credentials, AngelHttp.ClientInfo.DEFAULT);
        LoginBlock block = new LoginBlock(Path.of("data", "angel-login-blocked.txt"));
        LoginManager logins = new LoginManager(new AngelLogin(http, clock), block, (text, id) -> say(text), clock,
                Set.of(), credentials.maskedClient());
        AngelLogin.Result login = logins.loginNow(seconds -> {
            say("Waiting " + seconds + " seconds before trying again...");
            Thread.sleep(seconds * 1000);
        });
        if (login.kind() != AngelLogin.Kind.OK) {
            say("Login: FAILED - " + login.message());
            return 1;
        }
        say("Login: OK (client " + credentials.maskedClient() + ")");
        Path dir = Path.of("data", "candles");
        Files.createDirectories(dir);
        List<String> report = new ArrayList<>();
        try {
            CandleClient candles = new CandleClient(http);
            Settings settings = Settings.builder().build();
            for (Missed m : MISSED) {
                Command.Buy buy = read(m);
                Contract c = book.find(buy.option(), DAY);
                say("Fetching 1-minute candles of " + c.fullName() + " (" + c.tradingSymbol() + ")...");
                CandleClient.Answer a;
                try {
                    a = candles.oneMinute(login.session(), c.exchange(), c.token(), DAY.atTime(9, 15), DAY.atTime(15, 30));
                } catch (Exception e) {
                    report.add(m.name() + ": candles FAILED - " + Secrets.describe(e));
                    continue;
                }
                Files.writeString(dir.resolve(c.tradingSymbol() + "-" + DAY + ".json"), a.raw(), StandardCharsets.UTF_8);
                CandleReplay.Report r = CandleReplay.of(m.name() + " · " + c.fullName() + " · lot " + c.lotSize(), buy,
                        c.lotSize(), c.chargeKind(), m.posted(), a.candles(), settings, RULES);
                report.add(r.text());
                Thread.sleep(400); // Angel One allows a few historical requests a second
            }
        } finally {
            logins.logout();
            say("Logged out.");
        }
        String text = String.join("\n\n", report);
        Files.writeString(dir.resolve("report-" + DAY + ".txt"), text, StandardCharsets.UTF_8);
        say("\n" + text + "\n\nSaved in data/candles/. Nothing was written to the account.");
        return 0;
    }

    private static void say(String text) {
        System.out.println(text);
    }
}
