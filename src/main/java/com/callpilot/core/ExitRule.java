package com.callpilot.core;

/** How a position is closed. Every rule also obeys the stop loss and the square-off time. */
public enum ExitRule {
    /** Sell everything at the target. */
    FULL("Sell all at target"),
    /** Stop moves to the buy price at 1x risk; sell half at the target; trail the rest. */
    HALF_TRAIL("Book half + trail"),
    /** Trail the full quantity from the start; the target is ignored. */
    TRAIL("Trail everything"),
    /** Stay in until someone sends EXIT; the target is ignored. */
    MANUAL("Manual exit only");

    public final String label;

    ExitRule(String label) {
        this.label = label;
    }
}
