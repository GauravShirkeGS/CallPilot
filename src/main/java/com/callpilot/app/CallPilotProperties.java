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
        Options options,
        Telegram telegram) {

    public record Telegram(String apiUrl, String token, List<Long> allowedIds) {}

    /** Where Angel One's public instrument file comes from, and where the daily copy is kept. */
    public record Options(String instrumentUrl, String cacheDir) {}

    Settings toSettings() {
        Set<LocalDate> days = holidays == null ? Set.of()
                : holidays.stream().filter(h -> !h.isBlank()).map(LocalDate::parse).collect(Collectors.toSet());
        return new Settings(riskPerTrade, maxDailyLoss, maxTradesPerDay, maxCapitalPerTrade, entryTolerancePercent,
                entryExpiryMinutes, maxMessageAgeSeconds, defaultExitRule, enforceMarketHours,
                LocalTime.parse(marketOpen), LocalTime.parse(lastEntry), LocalTime.parse(squareOff), days,
                totalCapital, maxOpenTrades, optionEntryTolerancePercent);
    }
}
