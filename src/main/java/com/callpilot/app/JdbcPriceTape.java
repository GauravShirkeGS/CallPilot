package com.callpilot.app;

import com.callpilot.core.PriceTape;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Writes the price tape to the price_tick table in batches, on its own background thread. record() only adds to a
 * queue, so trading never waits for the database. If the database is down the batch is dropped with a warning: the
 * tape is for later replays, never for trading.
 */
public class JdbcPriceTape implements PriceTape, AutoCloseable {
    private static final Logger LOG = Logger.getLogger(JdbcPriceTape.class.getName());
    static final int BATCH = 1000;
    /** About a day of busy prices; beyond this new prices are dropped rather than filling the memory. */
    static final int MAX_QUEUED = 200_000;

    public record Tick(UUID callId, String symbol, BigDecimal price, Instant at) {}

    private final ConcurrentLinkedQueue<Tick> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicInteger dropped = new AtomicInteger();
    private final Consumer<List<Tick>> writer;
    private final ScheduledExecutorService thread;

    public JdbcPriceTape(JdbcTemplate jdbc) {
        this(batch -> jdbc.batchUpdate("INSERT INTO price_tick (call_id, symbol, price, at) VALUES (?, ?, ?, ?)",
                batch.stream().map(t -> new Object[] {t.callId(), t.symbol(), t.price(), Timestamp.from(t.at())}).toList()),
                true);
    }

    /** For tests: start=false leaves the background thread out, so flush() is called by hand. */
    JdbcPriceTape(Consumer<List<Tick>> writer, boolean start) {
        this.writer = writer;
        if (start) {
            thread = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "price-tape");
                t.setDaemon(true);
                return t;
            });
            thread.scheduleWithFixedDelay(this::flush, 2, 2, TimeUnit.SECONDS);
        } else {
            thread = null;
        }
    }

    @Override
    public void record(UUID callId, String symbol, BigDecimal price, Instant at) {
        if (queued.incrementAndGet() > MAX_QUEUED) {
            queued.decrementAndGet();
            if (dropped.getAndIncrement() == 0) {
                LOG.warning("Price tape: queue full, new prices are dropped until the database catches up.");
            }
            return;
        }
        queue.add(new Tick(callId, symbol, price, at));
    }

    /** Writes everything queued so far, in batches of BATCH. */
    synchronized void flush() {
        while (true) {
            List<Tick> batch = new ArrayList<>();
            Tick t;
            while (batch.size() < BATCH && (t = queue.poll()) != null) {
                batch.add(t);
            }
            if (batch.isEmpty()) {
                return;
            }
            queued.addAndGet(-batch.size());
            try {
                writer.accept(batch);
            } catch (RuntimeException e) {
                LOG.warning("Price tape: " + batch.size() + " prices could not be saved (" + e.getClass().getSimpleName()
                        + "). Trading is not affected.");
                return;
            }
        }
    }

    public int queued() {
        return queued.get();
    }

    @Override
    public void close() {
        if (thread != null) {
            thread.shutdown();
            try {
                thread.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        flush();
    }
}
