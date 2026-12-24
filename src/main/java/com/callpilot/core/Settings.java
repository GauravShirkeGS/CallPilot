package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

/** Limits that Telegram messages can never change. */
public record Settings(
        BigDecimal riskPerTrade,
        BigDecimal maxDailyLoss,
        int maxTradesPerDay,
        BigDecimal maxCapitalPerTrade,
        /** How far from ENTRY a buy may fill, in percent. */
        BigDecimal entryTolerancePercent,
        int entryExpiryMinutes,
        int maxMessageAgeSeconds,
        ExitRule defaultExitRule,
        boolean enforceMarketHours,
        LocalTime marketOpen,
        LocalTime lastEntry,
        LocalTime squareOff,
        Set<LocalDate> holidays) {
}
