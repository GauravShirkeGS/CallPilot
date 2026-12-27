package com.callpilot.app;

import com.callpilot.core.ChannelHandler;
import com.callpilot.core.ChannelPost;
import com.callpilot.core.ContractBook;
import com.callpilot.core.ContractList;
import com.callpilot.core.PostLog;
import com.callpilot.core.PriceFeed;
import com.callpilot.core.Settings;
import com.callpilot.core.Store;
import com.callpilot.core.TradeCall;
import com.callpilot.core.TradingEngine;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Dry run, read-only: shows what CallPilot would decide for every recorded channel post, as a table. Nothing is
 * traded, saved or sent: the database connection is read-only, every call gets its own empty account ("no other trade
 * open"), there are no prices, so nothing is ever bought, and there is no Telegram.
 *
 * <p>Usage: {@code CallPilotDryRun [channel-id]}, from the project folder. The database login comes from the
 * environment variables the app uses (DB_URL, DB_USER, DB_PASSWORD), else from config/application.yml; it is never
 * printed. Contracts come from the newest data/instruments-*.json, so an
 * old post is matched to the nearest expiry still in that file.
 */
public final class CallPilotDryRun {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.ENGLISH).withZone(IST);

    /** The owner's four example posts (27 Dec 2026). */
    static final List<String> EXAMPLES = List.of(
            "Sensex 82700 pe\nBuy - 160 ++\nTg - 180 / 200 ++\nSl 100",
            "Sensex 82500 pe\nBuy - 125 ++\nTg 150 / 180 / 200 ++\nSl 90",
            "Sensex 82400 pe\nBuy - 170 - 180++\nTg - 220 / 250 ++\nSl 120\nRisky trade use low quantity",
            "🛢️ CRUDEOIL 7600PE\n📈 Above - 320\n🎯 TRG - 350/365/390+\n"
                    + "🛑 SL - 260\n📅 EX - JAN");

    private CallPilotDryRun() {
    }

    /** One call or refused post, with the channel's claimed results linked to it. */
    public static final class Row {
        public final long eventId;
        public final Instant time;
        public String tag = "";
        public String contract = "";
        public String entry = "";
        public String stopLoss = "";
        public String targets = "";
        public String decision = "";
        public String reason = "";
        public final List<String> claims = new ArrayList<>();

        Row(long eventId, Instant time) {
            this.eventId = eventId;
            this.time = time;
        }

        /** The claims in order. Plain price posts are counted, with the last one: "12 price posts, last 195". */
        public String claim() {
            if (claims.isEmpty()) {
                return "no result posted";
            }
            List<String> out = new ArrayList<>();
            int prices = 0, at = -1;
            String last = null;
            for (String c : claims) {
                if (c.matches("price [0-9]+([.][0-9]+)?")) {
                    if (prices++ == 0) {
                        at = out.size();
                        out.add("");
                    }
                    last = c.substring("price ".length());
                } else {
                    out.add(c);
                }
            }
            if (at >= 0) {
                out.set(at, prices == 1 ? "price " + last : prices + " price posts, last " + last);
            }
            return String.join(" → ", out);
        }
    }

    /** What the dry run found: the rows, and the updates that could not be linked to a call. */
    public record Result(List<Row> rows, List<String> unlinked, int ignored, int edits) {}

    /** Decides every post in order, with the app's own parser, handler and engine. Changes nothing. */
    public static Result run(List<ChannelPost> posts, ContractBook contracts, Settings settings) {
        MemoryLog log = new MemoryLog();
        Map<Long, Row> rows = new LinkedHashMap<>();
        List<String> unlinked = new ArrayList<>();
        int ignored = 0, edits = 0;
        for (ChannelPost post : posts) {
            MemoryStore store = new MemoryStore();
            Instant at = post.postedAt().plusSeconds(1);
            Clock clock = Clock.fixed(at, IST);
            TradingEngine engine = new TradingEngine(settings, NO_PRICES, store, (text, id) -> {}, clock, contracts);
            engine.start();
            new ChannelHandler(engine, (text, id) -> {}, log).onPost(post);
            PostLog.Entry e = log.entries.get(log.entries.size() - 1);
            switch (e.kind()) {
                case "CALL", "REFUSED" -> rows.put(post.eventId(), row(post, e, store, settings));
                case "UPDATE" -> {
                    Row call = e.linkedEvent() == null ? null : rows.get(e.linkedEvent());
                    if (call != null) {
                        call.claims.add(e.claim().summary());
                    } else {
                        unlinked.add(TIME.format(post.postedAt()) + " " + e.claim().summary());
                    }
                }
                case "EDIT" -> edits++;
                default -> ignored++;
            }
        }
        return new Result(new ArrayList<>(rows.values()), unlinked, ignored, edits);
    }

    private static Row row(ChannelPost post, PostLog.Entry e, MemoryStore store, Settings settings) {
        Row r = new Row(post.eventId(), post.postedAt());
        r.tag = e.tag() == null ? "" : e.tag().name();
        r.reason = oneLine(e.reason());
        TradeCall c = store.saved.isEmpty() ? null : store.saved.get(0);
        if (c == null) {
            r.contract = e.understood() == null ? "–" : e.understood();
            r.decision = "REFUSED";
            return r;
        }
        r.contract = c.name();
        r.entry = c.entryHigh != null ? plain(c.entry) + " - " + plain(c.entryHigh) : plain(c.entry) + (c.entryAbove ? " ++" : "");
        r.stopLoss = plain(c.stopLoss);
        r.targets = String.join(" / ", (c.targets == null || c.targets.isEmpty() ? List.of(c.target) : c.targets)
                .stream().map(CallPilotDryRun::plain).toList());
        if (c.watchOnly) {
            r.decision = "WATCH ONLY";
            r.reason = oneLine(c.watchReason);
        } else {
            int lots = settings.lotsPerTrade();
            r.decision = c.isOption() ? "BUY " + lots + (lots == 1 ? " lot (" : " lots (") + lots * c.lotSize() + ")"
                    : "BUY " + lots + (lots == 1 ? " share" : " shares");
        }
        return r;
    }

    /** The rows as a Markdown table. */
    public static String table(List<Row> rows) {
        StringBuilder b = new StringBuilder("| Time | Tag | Contract | Entry | SL | Targets | Decision | Reason | Channel's claimed result |\n")
                .append("|---|---|---|---|---|---|---|---|---|\n");
        for (Row r : rows) {
            b.append("| ").append(r.time == null ? "" : TIME.format(r.time)).append(" | ").append(r.tag).append(" | ")
                    .append(cell(r.contract)).append(" | ").append(r.entry).append(" | ").append(r.stopLoss).append(" | ")
                    .append(r.targets).append(" | ").append(r.decision).append(" | ").append(cell(r.reason)).append(" | ")
                    .append(cell(r.claim())).append(" |\n");
        }
        return b.toString();
    }

    /** Kept here so the logger keeps its level: the dry run prints its table, not the PLAN log of every post. */
    private static final java.util.logging.Logger QUIET = java.util.logging.Logger.getLogger("com.callpilot");

    public static void main(String[] args) throws Exception {
        QUIET.setLevel(java.util.logging.Level.WARNING);
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        Long channel = args.length > 0 ? Long.valueOf(args[0]) : null;
        Path file = newestInstrumentFile(Path.of("data"));
        ContractList contracts;
        try (InputStream in = Files.newInputStream(file)) {
            ScripMaster.Instruments all = ScripMaster.readAll(in);
            String name = file.getFileName().toString();
            contracts = new ContractList(LocalDate.parse(name.substring("instruments-".length(), name.length() - 5)),
                    all.options(), all.stocks());
        }
        Settings settings = Settings.builder().build();
        out.println("CallPilot dry run, read-only. Instruments: " + file.getFileName() + " (" + contracts.size()
                + " contracts). Account " + settings.accountName() + ", each call decided with no other trade open.");

        Instant exampleTime = java.time.ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant();
        List<ChannelPost> examples = new ArrayList<>();
        for (int i = 0; i < EXAMPLES.size(); i++) {
            examples.add(new ChannelPost(-(i + 1), 0, i + 1, null, "NEW", EXAMPLES.get(i), exampleTime.plusSeconds(i)));
        }
        out.println("\n## The four example posts (as if posted 28 Dec 10:00)\n");
        out.print(table(run(examples, contracts, settings).rows()));

        String url = System.getenv().getOrDefault("DB_URL", "jdbc:postgresql://localhost:5432/callpilot");
        String user = System.getenv().getOrDefault("DB_USER", localSetting("username", "callpilot"));
        String password = System.getenv().getOrDefault("DB_PASSWORD", localSetting("password", null));
        List<ChannelPost> posts = new ArrayList<>();
        try (Connection db = DriverManager.getConnection(url, user, password)) {
            db.setReadOnly(true);
            try (Statement st = db.createStatement()) {
                st.execute("SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY");
                try (ResultSet rs = st.executeQuery("SELECT * FROM channel_post_event"
                        + (channel == null ? "" : " WHERE channel_id = " + channel) + " ORDER BY posted_at, id")) {
                    while (rs.next()) {
                        posts.add(JdbcStore.post(rs));
                    }
                }
            }
        } catch (java.sql.SQLException e) {
            out.println("Could not read the database (" + e.getSQLState() + "). Set DB_URL, DB_USER and DB_PASSWORD.");
            System.exit(1);
        }
        Map<Long, List<ChannelPost>> byChannel = new LinkedHashMap<>();
        posts.stream().filter(p -> p.postedAt() != null)
                .forEach(p -> byChannel.computeIfAbsent(p.channelId(), k -> new ArrayList<>()).add(p));
        for (Map.Entry<Long, List<ChannelPost>> ch : byChannel.entrySet()) {
            Result result = run(ch.getValue(), contracts, settings);
            long buys = result.rows().stream().filter(r -> r.decision.startsWith("BUY")).count();
            long watch = result.rows().stream().filter(r -> r.decision.equals("WATCH ONLY")).count();
            long refused = result.rows().stream().filter(r -> r.decision.equals("REFUSED")).count();
            out.println("\n## Channel " + ch.getKey() + ": " + ch.getValue().size() + " posts\n");
            out.println(buys + " buy, " + watch + " watch only, " + refused + " refused; "
                    + result.ignored() + " not calls or updates, " + result.edits() + " edits, "
                    + result.unlinked().size() + " updates not linked to a call.\n");
            out.print(table(result.rows()));
            if (!result.unlinked().isEmpty()) {
                out.println("\nUpdates not linked to a call (saved as the channel's claim, left unlinked):");
                result.unlinked().forEach(u -> out.println("- " + u));
            }
        }
    }

    /**
     * A datasource value from config/application.yml, the git-ignored file the app itself reads, for when the
     * environment variable is not set. The value is only passed to the database driver, never printed.
     */
    private static String localSetting(String key, String fallback) {
        Path local = Path.of("config", "application.yml");
        if (!Files.exists(local)) {
            return fallback;
        }
        try {
            for (String line : Files.readAllLines(local, StandardCharsets.UTF_8)) {
                String t = line.strip();
                if (t.startsWith(key + ":")) {
                    String v = t.substring(key.length() + 1).strip();
                    if (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == '\'') && v.charAt(v.length() - 1) == v.charAt(0)) {
                        v = v.substring(1, v.length() - 1);
                    }
                    return v.isEmpty() ? fallback : v;
                }
            }
        } catch (java.io.IOException e) {
            return fallback;
        }
        return fallback;
    }

    static Path newestInstrumentFile(Path dir) throws java.io.IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().matches("instruments-\\d{4}-\\d{2}-\\d{2}\\.json"))
                    .max(Comparator.comparing(p -> p.getFileName().toString()))
                    .orElseThrow(() -> new IllegalStateException("No data/instruments-*.json: start the app once to download it."));
        }
    }

    private static String plain(BigDecimal v) {
        return v == null ? "" : v.stripTrailingZeros().toPlainString();
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replace('\n', ' ').trim();
    }

    private static String cell(String s) {
        return oneLine(s).replace("|", "/");
    }

    /** No prices at all: a call can be decided but never bought. */
    private static final PriceFeed NO_PRICES = new PriceFeed() {
        public void watch(String symbol, BigDecimal reference) {}
        public void unwatch(String symbol) {}
        public Optional<BigDecimal> latest(String symbol) { return Optional.empty(); }
        public boolean simulated() { return true; }
    };

    private static final class MemoryStore implements Store {
        final List<TradeCall> saved = new ArrayList<>();

        public void save(TradeCall c) { if (!saved.contains(c)) saved.add(c); }
        public List<TradeCall> loadCurrent(LocalDate today) { return List.of(); }
        public boolean isStopped() { return false; }
        public void setStopped(boolean stopped) {}
        public List<RuleResult> ruleResults() { return List.of(); }
    }

    /** The post log in memory, answering the same lookups as the database, so updates link the same way. */
    private static final class MemoryLog implements PostLog {
        final List<Entry> entries = new ArrayList<>();

        public void save(Entry e) { entries.add(e); }

        public Optional<Long> callEvent(long channelId, long messageId) {
            return entries.stream().filter(e -> isCall(e) && e.post().channelId() == channelId
                    && e.post().messageId() == messageId).map(e -> e.post().eventId()).findFirst();
        }

        public List<Long> callEvents(long channelId, Instant from, Instant upTo) {
            return entries.stream().filter(e -> isCall(e) && e.post().channelId() == channelId
                    && !e.post().postedAt().isBefore(from) && !e.post().postedAt().isAfter(upTo))
                    .map(e -> e.post().eventId()).toList();
        }

        private static boolean isCall(Entry e) {
            return e.kind().equals("CALL") || e.kind().equals("REFUSED");
        }
    }
}
