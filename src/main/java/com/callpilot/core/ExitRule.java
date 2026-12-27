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
    PROTECT("Stop to the buy price halfway, sell all at target 1");

    public final String label;

    ExitRule(String label) {
        this.label = label;
    }
}
