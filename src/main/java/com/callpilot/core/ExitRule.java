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
    LOCK("Lock target 1, step the stop up halfway, sell all at the last");

    public final String label;

    ExitRule(String label) {
        this.label = label;
    }
}
