package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Our own live price when the channel posted about a call (the call itself, ACTIVE, a target, a price, "SL hit", ...)
 * and one minute later, to check the channel's claims. A null price was not available: unknown, never guessed.
 */
public interface PostPrices {
    record Check(long eventId, UUID callId, String symbol, String post, Instant postedAt, BigDecimal atPost,
                 Instant laterAt, BigDecimal later) {}

    void save(Check check);

    PostPrices NONE = check -> {};
}
