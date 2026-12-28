package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Keeps the live price sequence of every bought call (the account's and the watch-only ones), from the buy until
 * square-off, so new exit rules can be replayed fairly later. record() must return at once: it is called while the
 * engine holds its lock, so the writing happens elsewhere.
 */
public interface PriceTape {
    void record(UUID callId, String symbol, BigDecimal price, Instant at);

    PriceTape NONE = (callId, symbol, price, at) -> {};
}
