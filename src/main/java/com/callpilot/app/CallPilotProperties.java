package com.callpilot.app;

import com.callpilot.core.ExitRule;
import com.callpilot.core.Settings;
import com.callpilot.core.Tag;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The "callpilot" section of application.yml. */
@ConfigurationProperties("callpilot")
public record CallPilotProperties(
        Account account,
        BigDecimal entryTolerancePercent,
        BigDecimal optionEntryTolerancePercent,
        /** "160 ++" or ABOVE on an option: buy up to this many percent above the entry. */
        BigDecimal aboveMaxPercent,
        int entryExpiryMinutes,
        int maxMessageAgeSeconds,
        ExitRule defaultExitRule,
        boolean enforceMarketHours,
        String marketOpen,
        String lastEntry,
        String squareOff,
        List<String> holidays,
        double simulatedStepPercent,
        Options options,
        Telegram telegram,
        /** simulated (default) or angelone. */
        String feed,
        Angel angel) {

    public static final String SIMULATED = "simulated";
    public static final String ANGELONE = "angelone";
    /** Live prices always close trades by this time, whatever square-off says. */
    static final LocalTime LIVE_LATEST_SQUARE_OFF = LocalTime.of(15, 10);

    /**
     * The one virtual account. Empty values take the owner's defaults (SMALL, 15,000, floor 10,500, 1 lot, 1 trade at
     * a time, 3 a day, risk 2,100 a trade and 2,100 a day, NORMAL and RISKY, no stocks). fullEnabled must stay false:
     * the FULL account is not built.
     */
    public record Account(String name, BigDecimal capital, BigDecimal floor, Integer lotsPerTrade, Integer maxOpenTrades,
                          Integer maxTradesPerDay, BigDecimal maxRiskPerTrade, BigDecimal maxDailyLoss,
                          List<Tag> tradeTags, Boolean tradeStocks, Boolean fullEnabled, Boolean fitLots,
                          Boolean floorStops) {}

    public record Telegram(String apiUrl, String token, List<Long> allowedIds) {}

    /**
     * Angel One addresses and the client headers the docs ask for. Defaults are used when empty. No secrets here:
     * the four ANGEL_ values come only from environment variables.
     */
    public record Angel(String apiUrl, String streamUrl, String clientLocalIp, String clientPublicIp, String macAddress,
                        String blockFile) {}

    /** The chosen feed, checked. */
    public String feedName() {
        String f = feed == null || feed.isBlank() ? SIMULATED : feed.trim().toLowerCase(java.util.Locale.ROOT);
        if (!f.equals(SIMULATED) && !f.equals(ANGELONE)) {
            throw new IllegalStateException("callpilot.feed must be simulated or angelone, not \"" + feed + "\".");
        }
        return f;
    }

    public boolean live() {
        return feedName().equals(ANGELONE);
    }

    Set<LocalDate> holidayDates() {
        return holidays == null ? Set.of()
                : holidays.stream().filter(h -> !h.isBlank()).map(LocalDate::parse).collect(Collectors.toSet());
    }

    /** Where Angel One's public instrument file comes from, and where the daily copy is kept. */
    public record Options(String instrumentUrl, String cacheDir) {}

    /**
     * With live prices, market hours and holidays are always enforced and trades close by 15:10 at the latest.
     * Refuses to start with full-enabled: true, because only the SMALL account exists.
     */
    Settings toSettings() {
        Account a = account == null ? new Account(null, null, null, null, null, null, null, null, null, null, null, null, null) : account;
        if (Boolean.TRUE.equals(a.fullEnabled())) {
            throw new IllegalStateException("callpilot.account.full-enabled is true, but the FULL account is not built. "
                    + "Set it to false: CallPilot trades the SMALL account only.");
        }
        boolean live = live();
        LocalTime close = LocalTime.parse(squareOff);
        if (live && close.isAfter(LIVE_LATEST_SQUARE_OFF)) {
            close = LIVE_LATEST_SQUARE_OFF;
        }
        Settings.Builder b = Settings.builder()
                .entryExpiryMinutes(entryExpiryMinutes).maxMessageAgeSeconds(maxMessageAgeSeconds)
                .enforceMarketHours(enforceMarketHours || live).marketOpen(LocalTime.parse(marketOpen))
                .lastEntry(LocalTime.parse(lastEntry)).squareOff(close).holidays(holidayDates());
        if (a.name() != null && !a.name().isBlank()) b.accountName(a.name().trim());
        if (a.capital() != null) b.capital(a.capital());
        if (a.floor() != null) b.floor(a.floor());
        if (a.lotsPerTrade() != null) b.lotsPerTrade(a.lotsPerTrade());
        if (a.maxOpenTrades() != null) b.maxOpenTrades(a.maxOpenTrades());
        if (a.maxTradesPerDay() != null) b.maxTradesPerDay(a.maxTradesPerDay());
        if (a.maxRiskPerTrade() != null) b.maxRiskPerTrade(a.maxRiskPerTrade());
        if (a.maxDailyLoss() != null) b.maxDailyLoss(a.maxDailyLoss());
        if (a.tradeTags() != null && !a.tradeTags().isEmpty()) b.tradeTags(EnumSet.copyOf(a.tradeTags()));
        if (a.tradeStocks() != null) b.tradeStocks(a.tradeStocks());
        if (a.fitLots() != null) b.fitLots(a.fitLots());
        if (a.floorStops() != null) b.floorStops(a.floorStops());
        if (entryTolerancePercent != null) b.entryTolerancePercent(entryTolerancePercent);
        if (optionEntryTolerancePercent != null) b.optionEntryTolerancePercent(optionEntryTolerancePercent);
        if (aboveMaxPercent != null) b.aboveMaxPercent(aboveMaxPercent);
        if (defaultExitRule != null) b.mainRule(defaultExitRule);
        return b.build();
    }
}
