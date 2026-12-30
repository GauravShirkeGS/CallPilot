package com.callpilot.app;

import com.callpilot.core.DailySummary;
import com.callpilot.core.TradingEngine;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.logging.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends the day's summary once per trading day at 15:35, or at the next start (marked late) if the app was off. */
@Component
public class SummaryRunner {
    private static final Logger LOG = Logger.getLogger(SummaryRunner.class.getName());
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final JdbcStore store;
    private final TradingEngine engine;
    private final TelegramBot bot;
    private final Set<LocalDate> holidays;

    public SummaryRunner(JdbcStore store, TradingEngine engine, TelegramBot bot, CallPilotProperties p) {
        this.store = store;
        this.engine = engine;
        this.bot = bot;
        this.holidays = p.toSettings().holidays();
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 20_000)
    public void tick() {
        try {
            LocalDateTime now = LocalDateTime.now(IST);
            LocalDate day = DailySummary.due(now, store.summaryDay(), holidays);
            if (day == null) {
                return;
            }
            String text = DailySummary.text(day, now, DailySummary.late(day, now), store.callsOf(day), store.claimsOf(day),
                    store.skippedOf(day), engine.snapshot().account().total());
            store.setSummaryDay(day);
            bot.send(text, null);
        } catch (RuntimeException e) {
            LOG.warning("Daily summary not sent (" + e.getClass().getSimpleName() + "). Tried again in 15 seconds.");
        }
    }
}
