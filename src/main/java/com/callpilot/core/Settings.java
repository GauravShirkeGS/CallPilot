package com.callpilot.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.Set;

/**
 * Limits that Telegram messages can never change. All of them come from application.yml.
 *
 * @param accountName           the one virtual account, SMALL
 * @param capital               the account's capital; total = capital + every realised result, purse = min(capital, total)
 * @param floor                 new trades stop when the total falls to this, until RESUME
 * @param lotsPerTrade          lots bought per trade (shares for a stock)
 * @param maxOpenTrades         trades open or waiting at the same time; 0 = no limit
 * @param maxTradesPerDay       0 = no daily count
 * @param maxRiskPerTrade       most one trade may lose at its stop loss, counted from the top of the entry, before charges
 * @param maxDailyLoss          today's losses plus what open trades could still lose
 * @param tradeTags             tags the account trades (NORMAL, RISKY); BTST is never traded
 * @param tradeStocks           false: stock calls are watch only, the account trades option lots
 * @param entryTolerancePercent stocks: how far from the entry a buy may fill
 * @param optionEntryTolerancePercent options with a plain entry ("Buy 160"): the same, on the premium
 * @param aboveMaxPercent       options "160 ++" or ABOVE 160: from 160 up to this many percent higher
 * @param mainRule              how the account's trades are closed
 * @param fitLots               true: the most lots that fit both the purse and maxRiskPerTrade, at least 1 (lowering
 *                              the highest buy price if needed); false: lotsPerTrade lots
 * @param floorStops            true: new trades stop at the floor until RESUME; false: only a Telegram warning
 *                              (maxTradesPerDay 0 and maxDailyLoss 0 switch those limits off)
 */
public record Settings(
        String accountName,
        BigDecimal capital,
        BigDecimal floor,
        int lotsPerTrade,
        int maxOpenTrades,
        int maxTradesPerDay,
        BigDecimal maxRiskPerTrade,
        BigDecimal maxDailyLoss,
        Set<Tag> tradeTags,
        boolean tradeStocks,
        BigDecimal entryTolerancePercent,
        BigDecimal optionEntryTolerancePercent,
        BigDecimal aboveMaxPercent,
        int entryExpiryMinutes,
        int maxMessageAgeSeconds,
        ExitRule mainRule,
        boolean enforceMarketHours,
        LocalTime marketOpen,
        LocalTime lastEntry,
        LocalTime squareOff,
        Set<LocalDate> holidays,
        boolean fitLots,
        boolean floorStops) {

    public Settings {
        tradeTags = Set.copyOf(tradeTags);
        holidays = Set.copyOf(holidays);
        if (tradeTags.contains(Tag.BTST)) {
            throw new IllegalArgumentException("BTST calls are never traded: remove BTST from trade-tags");
        }
        if (lotsPerTrade < 1) {
            throw new IllegalArgumentException("lots-per-trade must be at least 1");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.accountName = accountName;
        b.capital = capital;
        b.floor = floor;
        b.lotsPerTrade = lotsPerTrade;
        b.maxOpenTrades = maxOpenTrades;
        b.maxTradesPerDay = maxTradesPerDay;
        b.maxRiskPerTrade = maxRiskPerTrade;
        b.maxDailyLoss = maxDailyLoss;
        b.tradeTags = tradeTags;
        b.tradeStocks = tradeStocks;
        b.entryTolerancePercent = entryTolerancePercent;
        b.optionEntryTolerancePercent = optionEntryTolerancePercent;
        b.aboveMaxPercent = aboveMaxPercent;
        b.entryExpiryMinutes = entryExpiryMinutes;
        b.maxMessageAgeSeconds = maxMessageAgeSeconds;
        b.mainRule = mainRule;
        b.enforceMarketHours = enforceMarketHours;
        b.marketOpen = marketOpen;
        b.lastEntry = lastEntry;
        b.squareOff = squareOff;
        b.holidays = holidays;
        b.fitLots = fitLots;
        b.floorStops = floorStops;
        return b;
    }

    /** The defaults are the owner's rules (27 Dec 2026), the same as in application.yml. */
    public static final class Builder {
        private String accountName = "SMALL";
        private BigDecimal capital = new BigDecimal("15000");
        private BigDecimal floor = new BigDecimal("10500");
        private int lotsPerTrade = 1;
        private int maxOpenTrades = 1;
        private int maxTradesPerDay = 3;
        private BigDecimal maxRiskPerTrade = new BigDecimal("2100");
        private BigDecimal maxDailyLoss = new BigDecimal("2100");
        private Set<Tag> tradeTags = EnumSet.of(Tag.NORMAL, Tag.RISKY);
        private boolean tradeStocks = false;
        private BigDecimal entryTolerancePercent = new BigDecimal("0.3");
        private BigDecimal optionEntryTolerancePercent = new BigDecimal("1.0");
        private BigDecimal aboveMaxPercent = new BigDecimal("2");
        private int entryExpiryMinutes = 30;
        private int maxMessageAgeSeconds = 60;
        private ExitRule mainRule = ExitRule.T1;
        private boolean enforceMarketHours = false;
        private LocalTime marketOpen = LocalTime.of(9, 15);
        private LocalTime lastEntry = LocalTime.of(15, 0);
        private LocalTime squareOff = LocalTime.of(15, 10);
        private Set<LocalDate> holidays = Set.of();
        private boolean fitLots = false;
        private boolean floorStops = true;

        public Builder accountName(String v) { accountName = v; return this; }
        public Builder capital(BigDecimal v) { capital = v; return this; }
        public Builder floor(BigDecimal v) { floor = v; return this; }
        public Builder lotsPerTrade(int v) { lotsPerTrade = v; return this; }
        public Builder maxOpenTrades(int v) { maxOpenTrades = v; return this; }
        public Builder maxTradesPerDay(int v) { maxTradesPerDay = v; return this; }
        public Builder maxRiskPerTrade(BigDecimal v) { maxRiskPerTrade = v; return this; }
        public Builder maxDailyLoss(BigDecimal v) { maxDailyLoss = v; return this; }
        public Builder tradeTags(Set<Tag> v) { tradeTags = v; return this; }
        public Builder tradeStocks(boolean v) { tradeStocks = v; return this; }
        public Builder entryTolerancePercent(BigDecimal v) { entryTolerancePercent = v; return this; }
        public Builder optionEntryTolerancePercent(BigDecimal v) { optionEntryTolerancePercent = v; return this; }
        public Builder aboveMaxPercent(BigDecimal v) { aboveMaxPercent = v; return this; }
        public Builder entryExpiryMinutes(int v) { entryExpiryMinutes = v; return this; }
        public Builder maxMessageAgeSeconds(int v) { maxMessageAgeSeconds = v; return this; }
        public Builder mainRule(ExitRule v) { mainRule = v; return this; }
        public Builder enforceMarketHours(boolean v) { enforceMarketHours = v; return this; }
        public Builder marketOpen(LocalTime v) { marketOpen = v; return this; }
        public Builder lastEntry(LocalTime v) { lastEntry = v; return this; }
        public Builder squareOff(LocalTime v) { squareOff = v; return this; }
        public Builder holidays(Set<LocalDate> v) { holidays = v; return this; }
        public Builder fitLots(boolean v) { fitLots = v; return this; }
        public Builder floorStops(boolean v) { floorStops = v; return this; }

        public Settings build() {
            return new Settings(accountName, capital, floor, lotsPerTrade, maxOpenTrades, maxTradesPerDay, maxRiskPerTrade,
                    maxDailyLoss, tradeTags, tradeStocks, entryTolerancePercent, optionEntryTolerancePercent,
                    aboveMaxPercent, entryExpiryMinutes, maxMessageAgeSeconds, mainRule, enforceMarketHours, marketOpen,
                    lastEntry, squareOff, holidays, fitLots, floorStops);
        }
    }
}
