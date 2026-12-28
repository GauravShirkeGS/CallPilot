package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Recent index levels (NIFTY, SENSEX, ...), for information saved with each call. An index level is never an option
 * price: the engine never trades or exits on it. A value is known only when a sample exists at most MAX_GAP before
 * the moment asked for; otherwise it is unknown, never guessed.
 */
public class IndexHistory {
    public static final Duration KEEP = Duration.ofMinutes(30);
    public static final Duration MAX_GAP = Duration.ofSeconds(60);

    private record Sample(Instant at, BigDecimal level) {}

    private final Map<String, Deque<Sample>> samples = new HashMap<>();

    /** Gives no values at all: for simulated prices and tests. */
    public static final IndexHistory NONE = new IndexHistory() {
        @Override
        public synchronized void record(String index, Instant at, BigDecimal level) {
        }
    };

    public synchronized void record(String index, Instant at, BigDecimal level) {
        Deque<Sample> d = samples.computeIfAbsent(index, k -> new ArrayDeque<>());
        if (!d.isEmpty() && at.isBefore(d.peekLast().at())) {
            return; // samples arrive in time order
        }
        d.addLast(new Sample(at, level));
        while (!d.isEmpty() && d.peekFirst().at().isBefore(at.minus(KEEP))) {
            d.pollFirst();
        }
    }

    /** The level at a moment: the last sample at or before it, if not older than MAX_GAP. */
    public synchronized Optional<BigDecimal> levelAt(String index, Instant at) {
        if (index == null) {
            return Optional.empty();
        }
        Deque<Sample> d = samples.get(index);
        if (d == null) {
            return Optional.empty();
        }
        Sample best = null;
        for (Sample s : d) {
            if (s.at().isAfter(at)) {
                break;
            }
            best = s;
        }
        if (best == null || Duration.between(best.at(), at).compareTo(MAX_GAP) > 0) {
            return Optional.empty();
        }
        return Optional.of(best.level());
    }

    /** The change in points over the window before the moment; unknown unless both ends are known. */
    public Optional<BigDecimal> move(String index, Instant at, Duration window) {
        Optional<BigDecimal> now = levelAt(index, at);
        Optional<BigDecimal> before = levelAt(index, at.minus(window));
        return now.isPresent() && before.isPresent() ? Optional.of(now.get().subtract(before.get())) : Optional.empty();
    }
}
