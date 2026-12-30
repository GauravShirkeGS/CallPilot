package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Angel One's intraday equity charges (angelone.in/pricing, checked 27 Dec 2026). */
class EquityChargesTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 28);

    @Test
    void brokerageIsTheLowerOf20Or0point1PercentButAtLeast5() {
        // ₹1,000: 0.1% is ₹1, so the minimum ₹5. + exchange 0.03 + SEBI 0.001, + 18% GST, + stamp 0.03
        assertEquals(new BigDecimal("5.97"), Charges.buy(Charges.Kind.EQUITY, new BigDecimal("100"), 10, DAY));
        // ₹1,00,000: 0.1% is ₹100, so ₹20. + exchange 3.07 + SEBI 0.10, + GST 4.17, + stamp 3.00
        assertEquals(new BigDecimal("30.34"), Charges.buy(Charges.Kind.EQUITY, new BigDecimal("1000"), 100, DAY));
        // Same sale: STT 0.025% (₹25) instead of stamp duty
        assertEquals(new BigDecimal("52.34"), Charges.sell(Charges.Kind.EQUITY, new BigDecimal("1000"), 100, DAY));
    }

    @Test
    void bseOtherOptionsUseTheLowRate() {
        // ₹10,000 premium: 20 + 0.50 exchange (0.005%) + 0.01 SEBI, + GST, + 0.30 stamp
        assertEquals(new BigDecimal("24.50"), Charges.buy(Charges.Kind.BSE_OPTION, new BigDecimal("100"), 100, DAY));
    }
}
