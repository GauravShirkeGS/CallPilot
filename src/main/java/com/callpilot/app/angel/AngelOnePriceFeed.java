package com.callpilot.app.angel;

import com.callpilot.core.CallPilotException;
import com.callpilot.core.ContractBook;
import com.callpilot.core.Instrument;
import com.callpilot.core.PriceFeed;
import com.callpilot.core.Stock;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Live last-traded prices from Angel One's WebSocket 2.0, for paper trading. Market data only.
 * <ul>
 * <li>Each watched stock or option is subscribed by its exact token: NSE stocks on exchange type 1, NSE F&O options
 * on 2, BSE F&O options on 4. An option's price is always its own premium; the index is never subscribed.</li>
 * <li>A "ping" every 25 seconds keeps the connection alive. When it drops, or nothing arrives for 70 seconds, it
 * reconnects after 1, 2, 5, 10, then every 30 seconds, and subscribes to everything again.</li>
 * <li>latest() is empty while disconnected, or when a contract had no update for 30 seconds.</li>
 * <li>A contract with no update for 20 seconds is refreshed with the market quote (mode FULL). Its last trade time
 * is kept, so an old trade never looks new: a new buy needs a trade in the last 60 seconds (entryPrice), and a sale
 * of a quiet contract uses the best bid (exitPrice).</li>
 * <li>Messages arrive on the WebSocket thread. This class only stores the price there and calls onUpdate, which
 * runs the engine on its own thread.</li>
 * </ul>
 */
public final class AngelOnePriceFeed implements PriceFeed {
    private static final Logger LOG = Logger.getLogger(AngelOnePriceFeed.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    static final Duration STALE = Duration.ofSeconds(30);
    static final Duration ENTRY_TRADE_AGE = Duration.ofSeconds(60);
    static final Duration QUIET = Duration.ofSeconds(20);
    static final Duration PING_EVERY = Duration.ofSeconds(25);
    static final Duration SILENT_LIMIT = Duration.ofSeconds(70);
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
    static final long[] RECONNECT_SECONDS = {1, 2, 5, 10, 30};
    private static final Map<String, Integer> EXCHANGE_TYPES = Map.of("NSE", 1, "NFO", 2, "BSE", 3, "BFO", 4);

    record Sub(String symbol, String exchange, int exchangeType, String token, BigDecimal tick) {
        String key() {
            return exchangeType + ":" + token;
        }
    }

    /** lastTrade null means unknown, which is never fresh. bid is the best bid from the last quote, or null. */
    record Quote(BigDecimal price, Instant receivedAt, Instant lastTrade, BigDecimal bid) {}

    private final Stream.Connector connector;
    private final URI streamUrl;
    private final AngelCredentials credentials;
    private final LoginManager logins;
    private final QuoteClient quoteClient;
    private final ContractBook contracts;
    private final Clock clock;
    private final Map<String, Sub> subs = new ConcurrentHashMap<>();
    private final Map<String, String> symbolByKey = new ConcurrentHashMap<>();
    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
    private final Set<String> warnedTick = ConcurrentHashMap.newKeySet();
    /** When each contract was last asked with the quote, so one contract is asked at most every 20 seconds. */
    private final Map<String, Instant> lastAsked = new ConcurrentHashMap<>();
    private volatile Runnable onUpdate = () -> { };
    private volatile boolean connected;
    private volatile Instant lastPriceAt;
    private ScheduledExecutorService scheduler;

    // Connection state, guarded by this.
    private Stream.Connection connection;
    private AngelSession connectedWith;
    private long generation;
    private int failures;
    private Instant nextConnect = Instant.EPOCH;
    private Instant connectStarted;
    private Instant lastMessage;
    private Instant lastPing;
    private Instant lastQuoteCall = Instant.EPOCH;
    private Instant lastQuoteWarning = Instant.EPOCH;
    private long correlation;

    public AngelOnePriceFeed(Stream.Connector connector, URI streamUrl, AngelCredentials credentials, LoginManager logins,
                             QuoteClient quoteClient, ContractBook contracts, Clock clock) {
        this.connector = connector;
        this.streamUrl = streamUrl;
        this.credentials = credentials;
        this.logins = logins;
        this.quoteClient = quoteClient;
        this.contracts = contracts;
        this.clock = clock;
    }

    /** Called after every new price. Must return at once. */
    public void onUpdate(Runnable r) {
        this.onUpdate = r;
    }

    /** Starts logging in and streaming on one background thread. */
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "angel-feed");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> safely(logins::tick), 0, 5, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(() -> safely(this::maintain), 1, 1, TimeUnit.SECONDS);
    }

    /** Spring calls this at shutdown. */
    public void close() {
        stop();
    }

    public void stop() {
        ScheduledExecutorService s;
        synchronized (this) {
            s = scheduler;
            scheduler = null;
            drop(null);
        }
        if (s != null) {
            s.shutdownNow();
        }
        logins.logout();
    }

    private static void safely(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            LOG.warning("Live price task failed: " + Secrets.describe(e));
        }
    }

    // ---- PriceFeed --------------------------------------------------------------------------

    @Override
    public boolean simulated() {
        return false;
    }

    @Override
    public void watch(String symbol, BigDecimal reference) {
        watch(new Instrument(symbol, null, null), reference);
    }

    @Override
    public void watch(Instrument i, BigDecimal reference) {
        String exchange = i.exchange();
        String token = i.token();
        BigDecimal tick = i.tickSize();
        if (token == null) {
            try {
                Stock s = contracts.findStock(i.symbol(), LocalDate.now(clock));
                exchange = s.exchange();
                token = s.token();
                tick = s.tickSize();
            } catch (CallPilotException e) {
                LOG.warning("No live price for " + i.symbol() + ": " + e.getMessage());
                return;
            }
        }
        Integer type = exchange == null ? null : EXCHANGE_TYPES.get(exchange);
        if (type == null) {
            LOG.warning("No live price for " + i.symbol() + ": unknown exchange " + exchange);
            return;
        }
        Sub sub = new Sub(i.symbol(), exchange, type, token, tick);
        Sub old = subs.put(sub.symbol(), sub);
        if (old != null && !old.key().equals(sub.key())) {
            symbolByKey.remove(old.key());
            quotes.remove(sub.symbol());
        }
        symbolByKey.put(sub.key(), sub.symbol());
        if (!sub.equals(old)) {
            send(1, List.of(sub));
        }
    }

    @Override
    public void unwatch(String symbol) {
        Sub s = subs.remove(symbol);
        if (s != null) {
            symbolByKey.remove(s.key());
            quotes.remove(symbol);
            lastAsked.remove(symbol);
            send(0, List.of(s));
        }
    }

    @Override
    public Optional<BigDecimal> latest(String symbol) {
        Quote q = fresh(symbol);
        return q == null ? Optional.empty() : Optional.of(q.price());
    }

    @Override
    public Optional<BigDecimal> entryPrice(String symbol) {
        Quote q = fresh(symbol);
        return q != null && tradedRecently(q) ? Optional.of(q.price()) : Optional.empty();
    }

    @Override
    public Optional<BigDecimal> exitPrice(String symbol) {
        Quote q = fresh(symbol);
        if (q == null) {
            return Optional.empty();
        }
        if (tradedRecently(q)) {
            return Optional.of(q.price());
        }
        return Optional.ofNullable(q.bid());
    }

    /** True while the stream is connected. */
    public boolean isConnected() {
        return connected;
    }

    @Override
    public boolean connected() {
        return connected;
    }

    @Override
    public Optional<Instant> lastPriceAt() {
        return Optional.ofNullable(lastPriceAt);
    }

    private Quote fresh(String symbol) {
        if (!connected) {
            return null;
        }
        Quote q = quotes.get(symbol);
        if (q == null || Duration.between(q.receivedAt(), clock.instant()).compareTo(STALE) > 0) {
            return null;
        }
        return q;
    }

    private boolean tradedRecently(Quote q) {
        return q.lastTrade() != null && Duration.between(q.lastTrade(), clock.instant()).compareTo(ENTRY_TRADE_AGE) <= 0;
    }

    // ---- Connection -------------------------------------------------------------------------

    /** Runs every second on the feed thread: connect, heartbeat, watchdog and quotes for quiet contracts. */
    public void maintain() {
        Instant now = clock.instant();
        Optional<AngelSession> session = logins.session();
        synchronized (this) {
            if (session.isEmpty()) {
                if (connection != null) {
                    drop("no Angel One session");
                }
                return;
            }
            if (connection != null && connectedWith != session.get()) {
                drop("new Angel One session");
                nextConnect = now;
            }
            if (connection == null) {
                if (!now.isBefore(nextConnect)) {
                    connect(session.get(), now);
                }
                return;
            }
            if (!connected) {
                if (Duration.between(connectStarted, now).compareTo(CONNECT_TIMEOUT) > 0) {
                    lost("no answer when connecting", false);
                }
                return;
            }
            if (Duration.between(lastMessage, now).compareTo(SILENT_LIMIT) > 0) {
                lost("nothing received for " + SILENT_LIMIT.toSeconds() + " seconds", false);
                return;
            }
            if (Duration.between(lastPing, now).compareTo(PING_EVERY) >= 0) {
                connection.sendText("ping");
                lastPing = now;
            }
        }
        refreshQuiet(session.get(), now);
    }

    private void connect(AngelSession session, Instant now) {
        long gen = ++generation;
        connectedWith = session;
        connectStarted = now;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", session.jwt());
        headers.put("x-api-key", credentials.apiKey());
        headers.put("x-client-code", credentials.clientCode());
        headers.put("x-feed-token", session.feedToken());
        try {
            connection = connector.open(streamUrl, headers, new Listener(gen));
        } catch (RuntimeException e) {
            connection = null;
            scheduleReconnect(now, Secrets.describe(e));
        }
    }

    /** Closes the connection on purpose. Its later callbacks are ignored. */
    private void drop(String why) {
        if (connection != null) {
            generation++;
            connection.close();
            connection = null;
            if (why != null) {
                LOG.info("Angel One price stream closed: " + why + ".");
            }
        }
        connected = false;
    }

    /** The connection failed or went silent: close it and reconnect after a growing delay. */
    private void lost(String why, boolean authRejected) {
        drop(null);
        scheduleReconnect(clock.instant(), why);
        if (authRejected) {
            logins.invalidate("the price stream refused the session");
        }
        onUpdate.run(); // prices are gone now; let the engine see that
    }

    private void scheduleReconnect(Instant now, String why) {
        long wait = RECONNECT_SECONDS[Math.min(failures, RECONNECT_SECONDS.length - 1)];
        failures++;
        nextConnect = now.plusSeconds(wait);
        LOG.warning("Angel One price stream lost (" + Secrets.mask(why) + "). Reconnecting in " + wait + " seconds.");
    }

    private final class Listener implements Stream.Listener {
        private final long gen;

        Listener(long gen) {
            this.gen = gen;
        }

        @Override
        public void onOpen() {
            synchronized (AngelOnePriceFeed.this) {
                if (gen != generation) {
                    return;
                }
                Instant now = clock.instant();
                connected = true;
                failures = 0;
                lastMessage = now;
                lastPing = now;
                LOG.info("Angel One price stream connected. Subscribing to " + subs.size() + " contracts.");
                send(1, List.copyOf(subs.values()));
            }
        }

        @Override
        public void onText(String text) {
            synchronized (AngelOnePriceFeed.this) {
                if (gen != generation) {
                    return;
                }
                lastMessage = clock.instant();
            }
            if (!"pong".equalsIgnoreCase(text.trim())) {
                String t = Secrets.mask(text);
                LOG.warning("Angel One price stream says: " + (t.length() > 300 ? t.substring(0, 300) : t));
            }
        }

        @Override
        public void onBinary(ByteBuffer message) {
            synchronized (AngelOnePriceFeed.this) {
                if (gen != generation) {
                    return;
                }
                lastMessage = clock.instant();
            }
            onPacket(LtpPacket.parse(message));
        }

        @Override
        public void onClosed(String reason, boolean authRejected) {
            synchronized (AngelOnePriceFeed.this) {
                if (gen != generation) {
                    return;
                }
                connection = null;
                lost(reason, authRejected);
            }
        }
    }

    // ---- Prices -----------------------------------------------------------------------------

    void onPacket(LtpPacket p) {
        if (p == null || p.price().signum() <= 0) {
            return;
        }
        String symbol = symbolByKey.get(p.exchangeType() + ":" + p.token());
        if (symbol == null) {
            return;
        }
        lastPriceAt = clock.instant();
        Instant traded = p.exchangeTimeMillis() > 0 ? Instant.ofEpochMilli(p.exchangeTimeMillis()) : null;
        Instant now = clock.instant();
        quotes.compute(symbol, (k, old) -> {
            if (old != null && old.lastTrade() != null && (traded == null || traded.isBefore(old.lastTrade()))) {
                return old; // older than what is already known: keep prices in order
            }
            return new Quote(p.price(), now, traded, old == null ? null : old.bid());
        });
        checkTick(symbol, p.price());
        onUpdate.run();
    }

    /** Asks the market quote for contracts that had no update for 20 seconds, at most once a second. */
    private void refreshQuiet(AngelSession session, Instant now) {
        if (Duration.between(lastQuoteCall, now).compareTo(Duration.ofSeconds(1)) < 0) {
            return;
        }
        List<Sub> quiet = subs.values().stream().filter(s -> {
            Quote q = quotes.get(s.symbol());
            Instant asked = lastAsked.get(s.symbol());
            return (q == null || Duration.between(q.receivedAt(), now).compareTo(QUIET) >= 0)
                    && (asked == null || Duration.between(asked, now).compareTo(QUIET) >= 0);
        }).limit(QuoteClient.MAX_TOKENS).toList();
        if (quiet.isEmpty()) {
            return;
        }
        lastQuoteCall = now;
        quiet.forEach(s -> lastAsked.put(s.symbol(), now));
        Map<String, List<String>> byExchange = quiet.stream().collect(Collectors.groupingBy(Sub::exchange,
                LinkedHashMap::new, Collectors.mapping(Sub::token, Collectors.toList())));
        List<QuoteClient.Quote> answer;
        try {
            answer = quoteClient.full(session, byExchange);
        } catch (QuoteClient.SessionRejected e) {
            logins.invalidate("the quote request refused the session");
            return;
        } catch (java.io.IOException e) {
            if (Duration.between(lastQuoteWarning, now).toMinutes() >= 1) {
                lastQuoteWarning = now;
                LOG.warning("Angel One quote failed: " + Secrets.describe(e));
            }
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        boolean any = false;
        for (QuoteClient.Quote q : answer) {
            Integer type = EXCHANGE_TYPES.get(q.exchange());
            String symbol = type == null ? null : symbolByKey.get(type + ":" + q.token());
            if (symbol == null) {
                continue;
            }
            any = true;
            Instant received = clock.instant();
            quotes.compute(symbol, (k, old) -> {
                if (old != null && old.lastTrade() != null
                        && (q.lastTrade() == null || q.lastTrade().isBefore(old.lastTrade()))) {
                    // The stream already had a newer trade: keep it, take the new best bid.
                    return new Quote(old.price(), received, old.lastTrade(), q.bestBid());
                }
                return new Quote(q.ltp(), received, q.lastTrade(), q.bestBid());
            });
            checkTick(symbol, q.ltp());
        }
        if (any) {
            onUpdate.run();
        }
    }

    /** Every real price is a whole number of ticks. If not, the conversion from paise is wrong. */
    private void checkTick(String symbol, BigDecimal price) {
        Sub s = subs.get(symbol);
        if (s != null && s.tick() != null && price.remainder(s.tick()).signum() != 0 && warnedTick.add(symbol)) {
            LOG.warning("Price " + price.toPlainString() + " for " + symbol + " is not a whole number of ticks of "
                    + s.tick().toPlainString() + ". Check the price conversion.");
        }
    }

    /** Subscribes (action 1) or unsubscribes (action 0), in last-traded-price mode. Only while connected. */
    private synchronized void send(int action, List<Sub> list) {
        if (!connected || connection == null || list.isEmpty()) {
            return;
        }
        Map<Integer, List<String>> byType = list.stream().collect(Collectors.groupingBy(Sub::exchangeType,
                LinkedHashMap::new, Collectors.mapping(Sub::token, Collectors.toList())));
        List<Map<String, Object>> tokenList = new ArrayList<>();
        byType.forEach((type, tokens) -> tokenList.add(Map.of("exchangeType", type, "tokens", tokens)));
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("correlationID", String.format("cp%08d", ++correlation % 100_000_000));
        message.put("action", action);
        message.put("params", Map.of("mode", 1, "tokenList", tokenList));
        try {
            connection.sendText(JSON.writeValueAsString(message));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
