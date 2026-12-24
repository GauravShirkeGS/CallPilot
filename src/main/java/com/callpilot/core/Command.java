package com.callpilot.core;

import java.math.BigDecimal;

/** Everything that can be asked for in a Telegram message. */
public sealed interface Command {
    /** rule and trail are null when the message did not give them. above means: never fill below the entry. */
    record Buy(String symbol, BigDecimal entry, BigDecimal stopLoss, BigDecimal target,
               ExitRule rule, BigDecimal trail, String reason, boolean above) implements Command {}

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
