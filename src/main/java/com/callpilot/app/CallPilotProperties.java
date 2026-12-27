package com.callpilot.app;

import com.callpilot.core.ExitRule;
import com.callpilot.core.Settings;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The "callpilot" section of application.yml. */
@ConfigurationProperties("callpilot")
public record CallPilotProperties(
        BigDecimal riskPerTrade,
        BigDecimal maxDailyLoss,
        int maxTradesPerDay,
        BigDecimal maxCapitalPerTrade,
        BigDecimal entryTolerancePercent,
        int entryExpiryMinutes,
        int maxMessageAgeSeconds,
        ExitRule defaultExitRule,
        boolean enforceMarketHours,
        String marketOpen,
        String lastEntry,
        String squareOff,
        List<String> holidays,
        double simulatedStepPercent,
        BigDecimal totalCapital,
        int maxOpenTrades,
        BigDecimal optionEntryTolerancePercent,
        /** "160 ++" or ABOVE on an option: buy up to this many percent above the entry. */
        BigDecimal aboveMaxPercent,
        Options options,
        Telegram telegram,
        /** simulated (default) or angelone. */
        String feed,
        Angel angel) {

    public static final String SIMULATED = "simulated";
    public static final String ANGELONE = "angelone";
    /** Live prices always close trades by this time, whatever square-off says. */
    static final LocalTime LIVE_LATEST_SQUARE_OFF = LocalTime.of(15, 10);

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

    /** With live prices, market hours and holidays are always enforced and trades close by 15:10 at the latest. */
    Settings toSettings() {
        boolean live = live();
        LocalTime close = LocalTime.parse(squareOff);
        if (live && close.isAfter(LIVE_LATEST_SQUARE_OFF)) {
            close = LIVE_LATEST_SQUARE_OFF;
        }
        return new Settings(riskPerTrade, maxDailyLoss, maxTradesPerDay, maxCapitalPerTrade, entryTolerancePercent,
                entryExpiryMinutes, maxMessageAgeSeconds, defaultExitRule, enforceMarketHours || live,
                LocalTime.parse(marketOpen), LocalTime.parse(lastEntry), close, holidayDates(),
                totalCapital, maxOpenTrades, optionEntryTolerancePercent,
                aboveMaxPercent == null ? BigDecimal.valueOf(2) : aboveMaxPercent);
    }
}
