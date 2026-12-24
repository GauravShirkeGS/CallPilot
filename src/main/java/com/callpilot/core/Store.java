package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface Store {
    /** Saves the call and all its positions together. */
    void save(TradeCall call);

    /** Calls of the given day, plus older ones that still have something open. */
    List<TradeCall> loadCurrent(LocalDate today);

    boolean isStopped();

    void setStopped(boolean stopped);

    /** Finished comparison positions, oldest first, only for calls where every rule has finished. */
    List<RuleResult> ruleResults();

    record RuleResult(ExitRule rule, BigDecimal net) {}
}
