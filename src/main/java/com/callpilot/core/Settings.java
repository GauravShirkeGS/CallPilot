package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

/** Limits that Telegram messages can never change. */
public record Settings(
        BigDecimal riskPerTrade,
        BigDecimal maxDailyLoss,
        /** 0 means no daily count. */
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
        Set<LocalDate> holidays,
        /** Most money in all open and waiting trades together. */
        BigDecimal totalCapital,
        /** Most trades open or waiting at the same time. 0 means no limit. */
        int maxOpenTrades,
        /** Entry tolerance for options, in percent of the premium. */
        BigDecimal optionEntryTolerancePercent,
        /** "160 ++" or "ABOVE 160" on an option: buy from 160 up to this many percent higher. */
        BigDecimal aboveMaxPercent) {

    public Settings(BigDecimal riskPerTrade, BigDecimal maxDailyLoss, int maxTradesPerDay, BigDecimal maxCapitalPerTrade,
                    BigDecimal entryTolerancePercent, int entryExpiryMinutes, int maxMessageAgeSeconds,
                    ExitRule defaultExitRule, boolean enforceMarketHours, LocalTime marketOpen, LocalTime lastEntry,
                    LocalTime squareOff, Set<LocalDate> holidays, BigDecimal totalCapital, int maxOpenTrades,
                    BigDecimal optionEntryTolerancePercent) {
        this(riskPerTrade, maxDailyLoss, maxTradesPerDay, maxCapitalPerTrade, entryTolerancePercent, entryExpiryMinutes,
                maxMessageAgeSeconds, defaultExitRule, enforceMarketHours, marketOpen, lastEntry, squareOff, holidays,
                totalCapital, maxOpenTrades, optionEntryTolerancePercent, BigDecimal.valueOf(2));
    }
}
