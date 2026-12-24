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
        Telegram telegram) {

    public record Telegram(String apiUrl, String token, List<Long> allowedIds) {}

    Settings toSettings() {
        Set<LocalDate> days = holidays == null ? Set.of()
                : holidays.stream().filter(h -> !h.isBlank()).map(LocalDate::parse).collect(Collectors.toSet());
        return new Settings(riskPerTrade, maxDailyLoss, maxTradesPerDay, maxCapitalPerTrade, entryTolerancePercent,
                entryExpiryMinutes, maxMessageAgeSeconds, defaultExitRule, enforceMarketHours,
                LocalTime.parse(marketOpen), LocalTime.parse(lastEntry), LocalTime.parse(squareOff), days);
    }
}
