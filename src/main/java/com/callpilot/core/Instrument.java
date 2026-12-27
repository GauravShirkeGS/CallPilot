package com.callpilot.core;

import java.math.BigDecimal;

/**
 * What a price feed needs for one stock or option: the symbol the engine uses as its key, the exchange segment
 * (NSE for stocks, NFO for NSE F&O, BSE F&O is BFO) and Angel One's token. Exchange and token are null for a stock
 * when prices are simulated. tickSize is in rupees, or null when not known.
 */
public record Instrument(String symbol, String exchange, String token, BigDecimal tickSize) {
    public Instrument(String symbol, String exchange, String token) {
        this(symbol, exchange, token, null);
    }
}
