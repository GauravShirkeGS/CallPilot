package com.callpilot.core;

import java.math.BigDecimal;

/**
 * One NSE stock in the EQ series from Angel One's instrument file, for example symbol TATASTEEL, trading symbol
 * TATASTEEL-EQ, token 3499. tickSize is in rupees (the file stores it in paise); null when not known.
 */
public record Stock(String symbol, String exchange, String token, String tradingSymbol, BigDecimal tickSize) {
}
