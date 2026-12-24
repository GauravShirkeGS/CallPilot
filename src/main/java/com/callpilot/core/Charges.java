package com.callpilot.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Estimated intraday charges using Zerodha's rates (zerodha.com/charges, checked 24 Dec 2026).
 * Check them against your own broker.
 */
public final class Charges {
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** Which rates apply. */
    public enum Kind { EQUITY, NSE_OPTION, BSE_INDEX_OPTION, BSE_OPTION }

    // Equity intraday (NSE).
    private static final BigDecimal BROKERAGE_RATE = new BigDecimal("0.0003");
    private static final BigDecimal BROKERAGE_MAX = new BigDecimal("20");
    private static final BigDecimal STT_SELL = new BigDecimal("0.00025");
    private static final BigDecimal EXCHANGE = new BigDecimal("0.0000307");

    // Options, all on premium.
    private static final BigDecimal OPTION_BROKERAGE = new BigDecimal("20");
    /** 0.15% on the sell side since 1 April 2026. */
    private static final BigDecimal OPTION_STT_SELL = new BigDecimal("0.0015");
    private static final BigDecimal NSE_OPTION_EXCHANGE = new BigDecimal("0.0003553");
    /** SENSEX and BANKEX options: 0.0325%, then 0.0355% from 1 January 2027. */
    private static final BigDecimal BSE_INDEX_EXCHANGE = new BigDecimal("0.000325");
    private static final BigDecimal BSE_INDEX_EXCHANGE_2027 = new BigDecimal("0.000355");
    private static final LocalDate BSE_INDEX_RISE = LocalDate.of(2027, 1, 1);
    /** Other BSE options (SENSEX50, stock options). */
    private static final BigDecimal BSE_OTHER_EXCHANGE = new BigDecimal("0.00005");

    // Both.
    private static final BigDecimal SEBI = new BigDecimal("0.000001");
    private static final BigDecimal STAMP_BUY = new BigDecimal("0.00003");
    private static final BigDecimal GST = new BigDecimal("0.18");

    private Charges() {
    }

    public static BigDecimal buy(BigDecimal price, int qty) {
        return buy(Kind.EQUITY, price, qty, LocalDate.now(IST));
    }

    public static BigDecimal sell(BigDecimal price, int qty) {
        return sell(Kind.EQUITY, price, qty, LocalDate.now(IST));
    }

    public static BigDecimal buy(Kind kind, BigDecimal price, int qty, LocalDate day) {
        return order(kind, price.multiply(BigDecimal.valueOf(qty)), true, day);
    }

    public static BigDecimal sell(Kind kind, BigDecimal price, int qty, LocalDate day) {
        return order(kind, price.multiply(BigDecimal.valueOf(qty)), false, day);
    }

    private static BigDecimal order(Kind kind, BigDecimal value, boolean buy, LocalDate day) {
        BigDecimal brokerage, exchange, tax;
        if (kind == Kind.EQUITY) {
            brokerage = value.multiply(BROKERAGE_RATE).min(BROKERAGE_MAX);
            exchange = EXCHANGE;
            tax = buy ? STAMP_BUY : STT_SELL;
        } else {
            brokerage = OPTION_BROKERAGE;
            exchange = switch (kind) {
                case NSE_OPTION -> NSE_OPTION_EXCHANGE;
                case BSE_INDEX_OPTION -> day.isBefore(BSE_INDEX_RISE) ? BSE_INDEX_EXCHANGE : BSE_INDEX_EXCHANGE_2027;
                default -> BSE_OTHER_EXCHANGE;
            };
            tax = buy ? STAMP_BUY : OPTION_STT_SELL;
        }
        BigDecimal fees = brokerage.add(value.multiply(exchange)).add(value.multiply(SEBI));
        return fees.add(fees.multiply(GST)).add(value.multiply(tax)).setScale(2, RoundingMode.HALF_UP);
    }
}
