package com.callpilot.core;

import java.math.BigDecimal;
import java.util.Optional;

/** Source of prices. Connect a broker by adding another implementation of this interface. */
public interface PriceFeed {
    /** Called when a symbol starts to matter. reference is the last known or expected price. */
    void watch(String symbol, BigDecimal reference);

    void unwatch(String symbol);

    /** Latest price. Must be empty when the price is missing or stale. */
    Optional<BigDecimal> latest(String symbol);

    boolean simulated();

    /** Only simulated feeds support this. */
    default void setPrice(String symbol, BigDecimal price) {
        throw new CallPilotException("PRICE only works with simulated prices.");
    }
}
