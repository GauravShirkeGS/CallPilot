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

    public DashboardController(TradingEngine engine, JdbcStore store, HealthRunner health) {
        this.engine = engine;
        this.store = store;
        this.health = health;
    }

    @GetMapping(value = "/", produces = "text/html;charset=UTF-8")
    public String dashboard() {
        return DashboardPage.render(engine.snapshot(), store.latestPosts(30), store.latestMessages(), Instant.now(), health.lines());
    }
}
