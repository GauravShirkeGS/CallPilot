package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;

/** Everything that can be asked for in a Telegram message. */
public sealed interface Command {
    /**
     * rule and trail are null when the message did not give them. above means: buy at the entry or higher, never
     * below ("160 ++" or "ABOVE 160"). entryHigh is the top of a range such as "170 - 180" (buy only from 170 to 180),
     * else null. targets holds every target, lowest first; target is the first one. option is null for a stock; for an
     * option, all prices are premiums.
     */
    record Buy(String symbol, BigDecimal entry, BigDecimal stopLoss, BigDecimal target,
               ExitRule rule, BigDecimal trail, String reason, boolean above, OptionSpec option,
               BigDecimal entryHigh, List<BigDecimal> targets, Tag tag) implements Command {
        public Buy {
            targets = targets == null || targets.isEmpty() ? List.of(target) : List.copyOf(targets);
            tag = tag == null ? Tag.NORMAL : tag;
        }

        public Buy(String symbol, BigDecimal entry, BigDecimal stopLoss, BigDecimal target,
                   ExitRule rule, BigDecimal trail, String reason, boolean above, OptionSpec option) {
            this(symbol, entry, stopLoss, target, rule, trail, reason, above, option, null, null, null);
        }

        public Buy(String symbol, BigDecimal entry, BigDecimal stopLoss, BigDecimal target,
                   ExitRule rule, BigDecimal trail, String reason, boolean above) {
            this(symbol, entry, stopLoss, target, rule, trail, reason, above, null);
        }
    }

    /**
     * The option named in a call. All expiry parts are null when the post gave no date (then the nearest expiry is
     * used). expiryYear alone is null when the post gave only day and month. expiryDay alone is null for a month such
     * as "EX - JAN": the monthly expiry, which is the last expiry of that month.
     */
    record OptionSpec(String underlying, BigDecimal strike, OptionType type,
                      Integer expiryDay, Integer expiryMonth, Integer expiryYear) {
        public boolean hasExpiry() {
            return expiryMonth != null;
        }

        public boolean isMonthly() {
            return expiryDay == null && expiryMonth != null;
        }

        public boolean matchesExpiry(LocalDate d) {
            return (expiryDay == null || d.getDayOfMonth() == expiryDay) && d.getMonthValue() == expiryMonth
                    && (expiryYear == null || d.getYear() == expiryYear);
        }

        public String label() {
            return underlying + " " + strike.stripTrailingZeros().toPlainString() + " " + type;
        }

        public String expiryText() {
            String month = Month.of(expiryMonth).getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toUpperCase(Locale.ROOT);
            String year = expiryYear == null ? "" : " " + expiryYear;
            return isMonthly() ? month + year + " monthly" : String.format(Locale.ENGLISH, "%02d %s", expiryDay, month) + year;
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
