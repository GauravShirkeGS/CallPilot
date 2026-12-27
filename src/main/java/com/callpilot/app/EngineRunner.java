package com.callpilot.app;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Runs the engine on its own thread after new prices, never on the WebSocket thread. Updates that arrive while a run
 * is waiting are merged into that run, which reads the newest prices, so the engine never falls behind or sees
 * prices out of order.
 */
public final class EngineRunner implements Runnable, AutoCloseable {
    private static final Logger LOG = Logger.getLogger(EngineRunner.class.getName());

    private final Runnable engine;
    private final AtomicBoolean queued = new AtomicBoolean();
    private final ExecutorService thread = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "engine-prices");
        t.setDaemon(true);
        return t;
    });

    public EngineRunner(Runnable engine) {
        this.engine = engine;
    }

    /** Returns at once. */
    @Override
    public void run() {
        if (queued.compareAndSet(false, true)) {
            thread.execute(() -> {
                queued.set(false);
                try {
                    engine.run();
                } catch (RuntimeException e) {
                    LOG.warning("Engine run after a price update failed: " + e);
                }
            });
        }
    }

    @Override
    public void close() {
        thread.shutdownNow();
    }
}
