package com.callpilot.core;

import java.math.BigDecimal;
import java.util.Optional;

/** Source of prices. Connect a broker by adding another implementation of this interface. */
public interface PriceFeed {
    /** Called when a symbol starts to matter. reference is the last known or expected price. */
    void watch(String symbol, BigDecimal reference);

    /** Like watch(symbol), with the exchange and token a live feed needs to subscribe to the exact contract. */
    default void watch(Instrument instrument, BigDecimal reference) {
        watch(instrument.symbol(), reference);
    }

    void unwatch(String symbol);

    /** Latest price. Must be empty when the price is missing or stale. */
    Optional<BigDecimal> latest(String symbol);

    /** Price a new buy may use. A live feed is empty here unless the contract really traded very recently. */
    default Optional<BigDecimal> entryPrice(String symbol) {
        return latest(symbol);
    }

    /** Price a sale would get. A live feed uses the best bid when the contract has not traded recently. */
    default Optional<BigDecimal> exitPrice(String symbol) {
        return latest(symbol);
    }

    boolean simulated();

    /** True while the feed's connection is up. A quiet contract with no new price is not a lost connection. */
    default boolean connected() {
        return true;
    }

    /** When the last live price arrived from the feed, if it tracks that. For information only. */
    default Optional<java.time.Instant> lastPriceAt() {
        return Optional.empty();
    }

    /** Only simulated feeds support this. */
    default void setPrice(String symbol, BigDecimal price) {
        throw new CallPilotException("PRICE only works with simulated prices.");
    }
}
