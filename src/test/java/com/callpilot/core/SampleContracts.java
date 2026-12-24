package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** A small contract list in the shape of Angel One's file, for tests. Today in the tests is Monday 28 Dec 2026. */
final class SampleContracts {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 28);

    static final List<Contract> ALL = List.of(
            c("SENSEX", "82000", OptionType.CE, "2026-12-24", 20, "BFO", "1000", "SENSEX26D2482000CE"),
            c("SENSEX", "82000", OptionType.CE, "2026-12-31", 20, "BFO", "1001", "SENSEX26DEC82000CE"),
            c("SENSEX", "82000", OptionType.CE, "2027-01-07", 25, "BFO", "1002", "SENSEX2710782000CE"),
            c("SENSEX", "82000", OptionType.PE, "2026-12-31", 20, "BFO", "1003", "SENSEX26DEC82000PE"),
            c("SENSEX", "82500", OptionType.CE, "2026-12-31", 20, "BFO", "1004", "SENSEX26DEC82500CE"),
            c("NIFTY", "26000", OptionType.CE, "2026-12-29", 65, "NFO", "2001", "NIFTY29DEC2626000CE"),
            c("NIFTY", "26000", OptionType.PE, "2026-12-29", 65, "NFO", "2002", "NIFTY29DEC2626000PE"),
            c("NIFTY", "26000", OptionType.PE, "2027-01-05", 65, "NFO", "2003", "NIFTY05JAN2726000PE"));

    static ContractList list() {
        return new ContractList(TODAY, ALL);
    }

    private static Contract c(String name, String strike, OptionType type, String expiry, int lot, String exchange,
                              String token, String symbol) {
        return new Contract(name, new BigDecimal(strike), type, LocalDate.parse(expiry), lot, exchange, token, symbol);
    }

    private SampleContracts() {
    }
}
