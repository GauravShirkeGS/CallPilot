package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/** Random prices for trying the app. They say nothing about whether a call would have made money. */
public class SimulatedPriceFeed implements PriceFeed {
    private record Quote(BigDecimal price, boolean fixed) {}

    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
    private final double stepPercent;

    public SimulatedPriceFeed(double stepPercent) {
        this.stepPercent = stepPercent;
    }

    @Override
    public void watch(String symbol, BigDecimal reference) {
        quotes.putIfAbsent(symbol, new Quote(reference, false));
    }

    @Override
    public void unwatch(String symbol) {
        quotes.remove(symbol);
    }

    @Override
    public Optional<BigDecimal> latest(String symbol) {
        return Optional.ofNullable(quotes.get(symbol)).map(Quote::price);
    }

    @Override
    public boolean simulated() {
        return true;
    }

    /** Sets a price by hand and stops random movement for that symbol. */
    @Override
    public void setPrice(String symbol, BigDecimal price) {
        if (quotes.computeIfPresent(symbol, (s, q) -> new Quote(price, true)) == null) {
            throw new CallPilotException("There is no active call for " + symbol + ".");
        }
    }

    public void step() {
        quotes.replaceAll((s, q) -> {
            if (q.fixed()) {
                return q;
            }
            double move = 1 + ThreadLocalRandom.current().nextGaussian() * stepPercent / 100;
            BigDecimal next = q.price().multiply(BigDecimal.valueOf(move)).setScale(2, RoundingMode.HALF_UP);
            return new Quote(next.max(new BigDecimal("0.05")), false);
        });
    }
}
