package com.callpilot.app;

import com.callpilot.core.SimulatedPriceFeed;
import com.callpilot.core.TradingEngine;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Moves the simulated prices once a second. A live feed would call engine.onPrices() on every new price instead. */
@Component
public class PriceTicker {
    private final SimulatedPriceFeed feed;
    private final TradingEngine engine;

    public PriceTicker(SimulatedPriceFeed feed, TradingEngine engine) {
        this.feed = feed;
        this.engine = engine;
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        feed.step();
        engine.onPrices();
    }
}
