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

    /** True after the account total fell to the floor. Only RESUME clears it. */
    default boolean isPaused() {
        return false;
    }

    default void setPaused(boolean paused) {
    }

    /**
     * The account's realised result after charges: closed calls traded before the given day. Watch-only and
     * UNRELIABLE calls are left out.
     */
    default BigDecimal accountResultBefore(LocalDate day) {
        return BigDecimal.ZERO;
    }

    /** Finished comparison positions, oldest first, only for calls where every rule has finished. */
    List<RuleResult> ruleResults();

    /**
     * The result of one comparison position after charges. watchOnly and tag come from its call; closedAt orders them.
     */
    /** repeat: a second try at the same option on the same day, left out of the channel's score. */
    record RuleResult(ExitRule rule, BigDecimal net, boolean watchOnly, Tag tag, java.time.Instant closedAt, boolean repeat) {
        public RuleResult(ExitRule rule, BigDecimal net) {
            this(rule, net, false, Tag.NORMAL, null);
        }

        public RuleResult(ExitRule rule, BigDecimal net, boolean watchOnly, Tag tag, java.time.Instant closedAt) {
            this(rule, net, watchOnly, tag, closedAt, false);
        }
    }
}
