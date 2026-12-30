package com.callpilot.core;

import java.time.LocalDate;

/** Finds the exact option contract for a call, or refuses with the reason. */
public interface ContractBook {
    /** Throws CallPilotException when no single exact contract is found. */
    Contract find(Command.OptionSpec spec, LocalDate today);

    /**
     * The NSE stock (EQ series) with this symbol, for live prices. Throws CallPilotException when it is not in the
     * list, or the list is not loaded.
     */
    default Stock findStock(String symbol, LocalDate today) {
        throw new CallPilotException("the stock list is not available");
    }

    /** Used when no contract list is connected: every option call is refused. */
    ContractBook NONE = (spec, today) -> {
        throw new CallPilotException("the option contract list is not available");
    };
}
