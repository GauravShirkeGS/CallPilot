package com.callpilot.app;

import com.callpilot.app.angel.AngelCredentials;
import com.callpilot.app.angel.AngelEndpoints;
import com.callpilot.app.angel.AngelHttp;
import com.callpilot.app.angel.AngelLogin;
import com.callpilot.app.angel.AngelOnePriceFeed;
import com.callpilot.app.angel.AngelSession;
import com.callpilot.app.angel.JdkStreamConnector;
import com.callpilot.app.angel.LoginBlock;
import com.callpilot.app.angel.LoginManager;
import com.callpilot.app.angel.QuoteClient;
import com.callpilot.app.angel.Secrets;
import com.callpilot.core.CallPilotException;
import com.callpilot.core.Command;
import com.callpilot.core.Contract;
import com.callpilot.core.Instrument;
import com.callpilot.core.OptionType;
import com.callpilot.core.Stock;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only check, run from STS with the contract as program arguments, for example "SENSEX 82000 CE",
 * "NIFTY 26000 PE 29 DEC" or "TATASTEEL". No database, no Telegram, no trading. It loads today's instrument file,
 * shows the contract, logs in, shows the last price, tries the price stream for a few seconds and logs out.
 * "--reset-login" clears a saved login block. Everything private is masked. Run it while CallPilot is stopped.
 */
public final class CallPilotCheck {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String INSTRUMENT_URL =
            "https://margincalculator.angelbroking.com/OpenAPI_File/files/OpenAPIScripMaster.json";

    private CallPilotCheck() {
    }

    public static void main(String[] args) throws Exception {
        System.exit(run(args));
    }

    static int run(String[] args) throws Exception {
        boolean reset = false;
        List<String> words = new ArrayList<>();
        for (String a : args) {
            if (a.equalsIgnoreCase("--reset-login")) {
                reset = true;
            } else {
                words.addAll(List.of(a.trim().split("\\s+")));
            }
        }
        words.removeIf(String::isBlank);
        LoginBlock block = new LoginBlock(Path.of("data", "angel-login-blocked.txt"));
        if (reset) {
            block.reset();
            say("Login block cleared. CallPilot may log in to Angel One again.");
            if (words.isEmpty()) {
                return 0;
            }
        }
        if (words.isEmpty()) {
            say("Give a contract as program arguments, for example: SENSEX 82000 CE   or   TATASTEEL");
            return 2;
        }

        Clock clock = Clock.system(IST);
        LocalDate today = LocalDate.now(clock);
        AngelContractBook book = new AngelContractBook(INSTRUMENT_URL, Path.of("data"), clock, Set.of(),
                (text, id) -> say(text));
        book.refresh();
        Instrument instrument;
        try {
            Command.OptionSpec spec = optionSpec(words);
            if (spec != null) {
                Contract c = book.find(spec, today);
                instrument = new Instrument(c.tradingSymbol(), c.exchange(), c.token(), c.tickSize());
                say("Contract:  " + c.fullName() + " (" + c.tradingSymbol() + ")");
                say("Exchange:  " + c.exchange() + (c.exchange().equals("NFO") ? " (NSE F&O)" : " (BSE F&O)"));
                say("Expiry:    " + c.expiryText());
                say("Lot size:  " + c.lotSize());
                say("Tick size: " + text(c.tickSize()));
                say("Token:     " + c.token());
            } else if (words.size() == 1) {
                Stock s = book.findStock(words.get(0), today);
                instrument = new Instrument(s.symbol(), s.exchange(), s.token(), s.tickSize());
                say("Stock:     " + s.symbol() + " (" + s.tradingSymbol() + ")");
                say("Exchange:  NSE");
                say("Lot size:  1");
                say("Tick size: " + text(s.tickSize()));
                say("Token:     " + s.token());
            } else {
                say("Not understood: \"" + String.join(" ", words) + "\". Write NAME STRIKE CE or PE, with an optional"
                        + " date (7 JAN, 29-12-2026), or one stock symbol. Nothing was guessed.");
                return 2;
            }
        } catch (CallPilotException e) {
            say("Contract:  NOT FOUND - " + e.getMessage());
            return 1;
        }

        AngelCredentials credentials;
        try {
            credentials = AngelCredentials.from(System::getenv);
        } catch (AngelCredentials.Missing e) {
            say(e.getMessage());
            return 1;
        }
        AngelHttp http = new AngelHttp(AngelEndpoints.DEFAULT_API, AngelHttp.jdk(), credentials, AngelHttp.ClientInfo.DEFAULT);
        LoginManager logins = new LoginManager(new AngelLogin(http, clock), block, (text, id) -> say(text), clock,
                Set.of(), credentials.maskedClient());
        AngelLogin.Result login = logins.loginNow(seconds -> {
            say("Waiting " + seconds + " seconds before trying again...");
            Thread.sleep(seconds * 1000);
        });
        if (login.kind() != AngelLogin.Kind.OK) {
            say("Login:     FAILED - " + login.message());
            return 1;
        }
        say("Login:     OK (client " + credentials.maskedClient() + ")");
        try {
            AngelSession session = login.session();
            QuoteClient quotes = new QuoteClient(http, IST);
            try {
                List<QuoteClient.Quote> q = quotes.full(session, Map.of(instrument.exchange(), List.of(instrument.token())));
                if (q.isEmpty()) {
                    say("Last price: none returned (the market may be closed)");
                } else {
                    QuoteClient.Quote x = q.get(0);
                    say("Last price: " + x.ltp().toPlainString() + " (last trade " + (x.lastTrade() == null ? "unknown"
                            : x.lastTrade().atZone(IST).toLocalDateTime()) + ", best bid " + text(x.bestBid()) + ")");
                }
            } catch (Exception e) {
                say("Last price: FAILED - " + Secrets.describe(e));
            }
            AngelOnePriceFeed feed = new AngelOnePriceFeed(new JdkStreamConnector(),
                    URI.create(AngelEndpoints.DEFAULT_STREAM), credentials, logins, quotes, book, clock);
            feed.watch(instrument, BigDecimal.ONE);
            Optional<BigDecimal> streamed = Optional.empty();
            for (int i = 0; i < 15 && streamed.isEmpty(); i++) {
                feed.maintain();
                Thread.sleep(1000);
                streamed = feed.latest(instrument.symbol());
            }
            say("Price stream: " + (feed.isConnected() ? "connected" : "NOT connected (see the log above)")
                    + streamed.map(p -> ", price " + p.toPlainString()).orElse(feed.isConnected()
                    ? ", no price in 15 seconds (normal when the market is closed)" : ""));
            feed.unwatch(instrument.symbol());
        } finally {
            logins.logout();
            say("Logged out.");
        }
        return 0;
    }

    /** NAME STRIKE CE|PE [day month [year] | dd-mm-yyyy], or null when the words are not an option. */
    static Command.OptionSpec optionSpec(List<String> words) {
        if (words.size() < 3) {
            return null;
        }
        List<String> w = words.stream().map(s -> s.toUpperCase(Locale.ROOT)).toList();
        OptionType type;
        try {
            type = OptionType.valueOf(w.get(2));
        } catch (IllegalArgumentException e) {
            return null;
        }
        BigDecimal strike;
        try {
            strike = new BigDecimal(w.get(1));
        } catch (NumberFormatException e) {
            return null;
        }
        List<String> date = w.subList(3, w.size());
        Integer day = null, month = null, year = null;
        try {
            if (date.size() == 1 && date.get(0).matches("\\d{1,2}-\\d{1,2}-\\d{4}")) {
                String[] p = date.get(0).split("-");
                day = Integer.parseInt(p[0]);
                month = Integer.parseInt(p[1]);
                year = Integer.parseInt(p[2]);
            } else if (date.size() == 2 || date.size() == 3) {
                day = Integer.parseInt(date.get(0));
                month = month(date.get(1));
                year = date.size() == 3 ? Integer.parseInt(date.get(2)) : null;
            } else if (!date.isEmpty()) {
                return null;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        if (day != null && (month == null || day < 1 || day > 31 || month < 1 || month > 12)) {
            return null;
        }
        return new Command.OptionSpec(w.get(0), strike, type, day, month, year);
    }

    private static Integer month(String s) {
        for (Month m : Month.values()) {
            if (m.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).equalsIgnoreCase(s)) {
                return m.getValue();
            }
        }
        return null;
    }

    private static String text(BigDecimal v) {
        return v == null ? "unknown" : "₹" + v.toPlainString();
    }

    private static void say(String text) {
        System.out.println(Secrets.mask(text));
    }
}
