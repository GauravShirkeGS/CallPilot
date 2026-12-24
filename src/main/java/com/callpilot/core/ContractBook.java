package com.callpilot.core;

import java.time.LocalDate;

/** Finds the exact option contract for a call, or refuses with the reason. */
public interface ContractBook {
    /** Throws CallPilotException when no single exact contract is found. */
    Contract find(Command.OptionSpec spec, LocalDate today);

    /** Used when no contract list is connected: every option call is refused. */
    ContractBook NONE = (spec, today) -> {
        throw new CallPilotException("the option contract list is not available");
    };
}
