package com.callpilot.app;

import com.callpilot.core.TradingEngine;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DashboardController {
    private final TradingEngine engine;
    private final JdbcStore store;
    private final HealthRunner health;
    private final com.callpilot.core.Settings settings;

    public DashboardController(TradingEngine engine, JdbcStore store, HealthRunner health, CallPilotProperties p) {
        this.engine = engine;
        this.store = store;
        this.health = health;
        this.settings = p.toSettings();
    }

    @GetMapping(value = "/", produces = "text/html;charset=UTF-8")
    public String dashboard() {
        java.time.LocalDate rulesFrom = store.rulesFrom();
        java.util.List<com.callpilot.core.TradeCall> finished = store.finishedOptionCalls();
        return DashboardPage.render(engine.snapshot(), store.latestPosts(30), store.latestMessages(), Instant.now(), health.lines(),
                com.callpilot.core.LotComparison.of(finished, settings, rulesFrom),
                store.claimsOf(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))),
                new DashboardPage.Periods(rulesFrom, store.accountResults(),
                        rulesFrom == null ? null : com.callpilot.core.RealMoneyLine.of(finished, settings, rulesFrom)));
    }
}
