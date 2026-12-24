package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Worked examples on ₹10,000 of premium (100 units at ₹100). */
class OptionChargesTest {
    private static final BigDecimal P = new BigDecimal("100");
    private static final LocalDate DEC = LocalDate.of(2026, 12, 31);
    private static final LocalDate JAN = LocalDate.of(2027, 1, 2);

    @Test
    void nseOptions() {
        // 20 + 3.553 exchange + 0.01 SEBI, + 18% GST on those, + 0.30 stamp duty
        assertEquals(new BigDecimal("28.10"), Charges.buy(Charges.Kind.NSE_OPTION, P, 100, DEC));
        // same fees, + 15.00 STT (0.15%) instead of stamp duty
        assertEquals(new BigDecimal("42.80"), Charges.sell(Charges.Kind.NSE_OPTION, P, 100, DEC));
    }

    @Test
    void bseSensexOptionsBeforeAndAfterTheJanuaryRise() {
        // 20 + 3.25 exchange (0.0325%) + 0.01, + GST, + 0.30
        assertEquals(new BigDecimal("27.75"), Charges.buy(Charges.Kind.BSE_INDEX_OPTION, P, 100, DEC));
        assertEquals(new BigDecimal("42.45"), Charges.sell(Charges.Kind.BSE_INDEX_OPTION, P, 100, DEC));
        // 0.0355% from 1 January 2027
        assertEquals(new BigDecimal("28.10"), Charges.buy(Charges.Kind.BSE_INDEX_OPTION, P, 100, JAN));
    }

    @Test
    void chargesFollowTheExchangeOfTheContract() {
        assertEquals(Charges.Kind.BSE_INDEX_OPTION, SampleContracts.ALL.get(1).chargeKind());
        assertEquals(Charges.Kind.NSE_OPTION, SampleContracts.ALL.get(5).chargeKind());
    }
}
