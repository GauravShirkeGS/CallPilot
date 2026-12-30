package com.callpilot.core;

/**
 * How a position is closed (owner's rules, 27 Dec 2026). Every rule also obeys the stop loss and the square-off time,
 * uses only our live prices (never the channel's claims), and after target 1 has been reached the stop is never below
 * the buy price.
 */
public enum ExitRule {
    /** The main rule: sell everything at the first target. */
    T1("Sell all at target 1"),
    /** Target 1 moves the stop to the buy price, target 2 moves it to target 1, and so on; the last target sells all. */
    STEP("Step the stop up each target, sell all at the last"),
    /** Halfway to target 1 moves the stop to the buy price; target 1 sells all. */
    PROTECT("Stop to the buy price halfway, sell all at target 1"),
    /**
     * Target 1 moves the stop to target 1; halfway to the next target, and that target, move it up again; the last
     * target sells all. Once the stop is at target 1 or higher, it sells only when the price is strictly below it.
     */
    LOCK("Lock target 1, step the stop up halfway, sell all at the last"),
    // ---- Background tests (owner, 29 Dec 2026), 1 lot each, never the account's rule.
    /** Own stop: the buy price minus the distance to target 1, never further away than the channel's stop. */
    OWN_SL_1("Own stop 1x the distance to target 1, sell all at target 1"),
    /** The same with 1.5 times the distance. */
    OWN_SL_1_5("Own stop 1.5x the distance to target 1, sell all at target 1"),
    /** A third of the way to target 1 moves the stop to the buy price; target 1 sells all. */
    PROTECT_THIRD("Stop to the buy price a third of the way, sell all at target 1"),
    /** Entry test: buy only after the channel says ACTIVE, within 30 minutes, if the price is in the entry. */
    /**
     * Owner, 30 Dec 2026: own stop (buy minus the distance to target 1, never further than the channel's), to the buy
     * price a third of the way to target 1; at target 1 the stop moves to target 1 (no sale), then halfway steps as in
     * LOCK; sell all at the last target. After target 1 only a price strictly below the stop sells.
     */
    SAFE_LOCK("Own stop, buy price a third of the way, lock target 1, step halfway, sell all at the last"),
    ENTRY_ACTIVE("Entry test: buy only after ACTIVE, sell all at target 1", true),
    /** Entry test: buy only when the price rises from below the entry to the entry or higher. */
    ENTRY_CROSS("Entry test: buy when the price rises through the entry, sell all at target 1", true);

    public final String label;
    /** An entry test is bought by its own entry rule, not with the call's other positions. */
    public final boolean entryTest;

    ExitRule(String label) {
        this(label, false);
    }

    ExitRule(String label, boolean entryTest) {
        this.label = label;
        this.entryTest = entryTest;
    }

    /** The stop a background position starts with: the channel's, or the own stop of OWN_SL_1 and OWN_SL_1_5. */
    public java.math.BigDecimal startStop(java.math.BigDecimal buy, java.math.BigDecimal channelStop, java.math.BigDecimal t1) {
        java.math.BigDecimal times = this == OWN_SL_1 || this == SAFE_LOCK ? java.math.BigDecimal.ONE
                : this == OWN_SL_1_5 ? new java.math.BigDecimal("1.5") : null;
        if (times == null || t1.compareTo(buy) <= 0) {
            return channelStop;
        }
        java.math.BigDecimal own = buy.subtract(t1.subtract(buy).multiply(times)).setScale(2, java.math.RoundingMode.UP);
        return own.max(channelStop);
    }
}
