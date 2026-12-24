package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.Locale;

/** Everything that can be asked for in a Telegram message. */
public sealed interface Command {
    /**
     * rule and trail are null when the message did not give them. above means: never fill below the entry.
     * option is null for a stock; for an option, entry, stopLoss and target are premiums.
     */
    record Buy(String symbol, BigDecimal entry, BigDecimal stopLoss, BigDecimal target,
               ExitRule rule, BigDecimal trail, String reason, boolean above, OptionSpec option) implements Command {
        public Buy(String symbol, BigDecimal entry, BigDecimal stopLoss, BigDecimal target,
                   ExitRule rule, BigDecimal trail, String reason, boolean above) {
            this(symbol, entry, stopLoss, target, rule, trail, reason, above, null);
        }
    }

    /**
     * The option named in a call. The expiry parts are all null when the post gave no date (then the nearest expiry
     * is used); expiryYear alone is null when the post gave only day and month.
     */
    record OptionSpec(String underlying, BigDecimal strike, OptionType type,
                      Integer expiryDay, Integer expiryMonth, Integer expiryYear) {
        public boolean hasExpiry() {
            return expiryDay != null;
        }

        public boolean matchesExpiry(LocalDate d) {
            return d.getDayOfMonth() == expiryDay && d.getMonthValue() == expiryMonth
                    && (expiryYear == null || d.getYear() == expiryYear);
        }

        public String label() {
            return underlying + " " + strike.stripTrailingZeros().toPlainString() + " " + type;
        }

        public String expiryText() {
            return String.format(Locale.ENGLISH, "%02d %s", expiryDay,
                    Month.of(expiryMonth).getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toUpperCase(Locale.ROOT))
                    + (expiryYear == null ? "" : " " + expiryYear);
        }
    }

    /** symbol may be a stock, an option underlying such as SENSEX, or "SENSEX 82000 CE". */
    record Exit(String symbol) implements Command {}

    record SellHalf(String symbol) implements Command {}

    /** symbol is null when the message was just "SL 149". */
    record MoveStop(String symbol, BigDecimal price) implements Command {}

    /** Only works with simulated prices. */
    record SetPrice(String symbol, BigDecimal price) implements Command {}

    record StopAll() implements Command {}

    record Resume() implements Command {}

    record Status() implements Command {}

    record Help() implements Command {}
}
