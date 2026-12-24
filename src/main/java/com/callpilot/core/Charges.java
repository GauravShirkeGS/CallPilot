package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Estimated NSE equity intraday charges, using Zerodha's 2026 rates. Check them against your own broker. */
public final class Charges {
    private static final BigDecimal BROKERAGE_RATE = new BigDecimal("0.0003");
    private static final BigDecimal BROKERAGE_MAX = new BigDecimal("20");
    private static final BigDecimal STT_SELL = new BigDecimal("0.00025");
    private static final BigDecimal EXCHANGE = new BigDecimal("0.0000307");
    private static final BigDecimal SEBI = new BigDecimal("0.000001");
    private static final BigDecimal STAMP_BUY = new BigDecimal("0.00003");
    private static final BigDecimal GST = new BigDecimal("0.18");

    private Charges() {
    }

    public static BigDecimal buy(BigDecimal price, int qty) {
        return order(price, qty, STAMP_BUY);
    }

    public static BigDecimal sell(BigDecimal price, int qty) {
        return order(price, qty, STT_SELL);
    }

    private static BigDecimal order(BigDecimal price, int qty, BigDecimal tax) {
        BigDecimal value = price.multiply(BigDecimal.valueOf(qty));
        BigDecimal fees = value.multiply(BROKERAGE_RATE).min(BROKERAGE_MAX)
                .add(value.multiply(EXCHANGE)).add(value.multiply(SEBI));
        return fees.add(fees.multiply(GST)).add(value.multiply(tax)).setScale(2, RoundingMode.HALF_UP);
    }
}
