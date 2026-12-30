package com.callpilot.app;

import com.callpilot.core.PriceFeed;
import com.callpilot.core.SimulatedPriceFeed;
import com.callpilot.core.TradingEngine;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Once a second: moves the random prices (simulated mode only) and checks every trade. With live prices the engine
 * also runs on every new price; this second-by-second check keeps the 15:10 close, expiry closes and the "no live
 * price" warning on time when no prices arrive.
 */
@Component
public class PriceTicker {
    private final PriceFeed feed;
    private final TradingEngine engine;

    public PriceTicker(PriceFeed feed, TradingEngine engine) {
        this.feed = feed;
        this.engine = engine;
    }

    @Scheduled(fixedDelay = 1000)
    public void tick() {
        if (feed instanceof SimulatedPriceFeed simulated) {
            simulated.step();
        }
        engine.onPrices();
    }
}
