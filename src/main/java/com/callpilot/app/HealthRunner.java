package com.callpilot.app;

import com.callpilot.app.angel.LoginBlock;
import com.callpilot.core.HealthMonitor;
import com.callpilot.core.HealthMonitor.Check;
import com.callpilot.core.PriceFeed;
import com.callpilot.core.TradingEngine;
import jakarta.annotation.PostConstruct;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the health checks every 10 seconds and records that the app is alive. The reader's health comes only from
 * the heartbeat reader.py writes every 30 seconds while it is connected to Telegram, never from the last post time.
 */
@Component
public class HealthRunner {
    private static final Logger LOG = Logger.getLogger(HealthRunner.class.getName());
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    /** Three missed heartbeats of 30 seconds. */
    static final Duration READER_SILENT = Duration.ofSeconds(90);
    static final int TAPE_BACKLOG = 50_000;
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final JdbcStore store;
    private final TradingEngine engine;
    private final PriceFeed feed;
    private final Clock clock = Clock.system(IST);
    private final HealthMonitor monitor;

    public HealthRunner(JdbcStore store, TradingEngine engine, PriceFeed feed, AngelContractBook contracts,
                        JdbcPriceTape tape, TelegramBot bot, CallPilotProperties p) {
        this.store = store;
        this.engine = engine;
        this.feed = feed;
        List<Check> checks = new ArrayList<>();
        if (!feed.simulated()) {
            checks.add(new Check(HealthMonitor.PRICES,
                    () -> feed.connected() ? null : "Live prices from Angel One are not connected"));
            String blockFile = p.angel() != null && p.angel().blockFile() != null && !p.angel().blockFile().isBlank()
                    ? p.angel().blockFile() : p.options().cacheDir() + "/angel-login-blocked.txt";
            LoginBlock block = new LoginBlock(Path.of(blockFile));
            checks.add(new Check("Angel One login", () -> block.isBlocked()
                    ? "Angel One login is blocked after refused logins (" + block.file() + "); delete it after checking" : null));
        }
        checks.add(new Check("Reader", this::readerProblem));
        checks.add(new Check("Contract list", () -> contracts.isReadyFor(LocalDate.now(clock)) ? null
                : "Today's contract list from Angel One is not loaded, so option calls are refused"));
        checks.add(new Check("Price tape", () -> tape.queued() > TAPE_BACKLOG
                ? "The price tape is falling behind (" + tape.queued() + " prices waiting)" : null));
        checks.add(new Check("Database", () -> {
            try {
                store.ping();
                return null;
            } catch (RuntimeException e) {
                return "The database cannot be reached";
            }
        }));
        this.monitor = new HealthMonitor(p.toSettings(), clock, bot, checks, new HealthMonitor.State() {
            public LocalDate readyDay() { return store.readyDay(); }
            public void setReadyDay(LocalDate day) { store.setReadyDay(day); }
        }, engine::markOpenUnreliable);
    }

    @PostConstruct
    void start() {
        monitor.appStarted(store.aliveAt());
        store.setAliveAt(clock.instant());
        engine.setExtraStatus(this::lines);
    }

    @Scheduled(fixedDelay = 10_000, initialDelay = 10_000)
    public void tick() {
        try {
            store.setAliveAt(clock.instant());
        } catch (RuntimeException e) {
            LOG.warning("Could not record that the app is alive (" + e.getClass().getSimpleName() + ")");
        }
        monitor.check();
    }

    String readerProblem() {
        Optional<Instant> beat = store.readerHeartbeat();
        if (beat.isEmpty()) {
            return "The channel reader (reader.py) has never sent a heartbeat: start it";
        }
        if (Duration.between(beat.get(), clock.instant()).compareTo(READER_SILENT) > 0) {
            return "The channel reader (reader.py) is not connected to Telegram: last heartbeat at "
                    + HMS.format(beat.get().atZone(IST));
        }
        return null;
    }

    /** Health lines plus information that is not a check: last channel post and last live price. */
    public List<String> lines() {
        List<String> lines = new ArrayList<>(monitor.lines());
        try {
            lines.add("Last channel post: " + store.lastPostAt().map(this::when).orElse("none yet"));
        } catch (RuntimeException e) {
            lines.add("Last channel post: unknown");
        }
        if (!feed.simulated()) {
            lines.add("Last live price: " + feed.lastPriceAt().map(this::when).orElse("none since start"));
        }
        return lines;
    }

    private String when(Instant t) {
        return DateTimeFormatter.ofPattern("dd MMM HH:mm:ss").format(t.atZone(IST));
    }
}
