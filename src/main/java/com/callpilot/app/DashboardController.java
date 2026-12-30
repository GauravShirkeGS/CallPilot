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

    /** For each call of the day (default today): was the entry available after the post, were the claims possible. */
    @GetMapping(value = "/check", produces = "text/html;charset=UTF-8")
    public String check(@org.springframework.web.bind.annotation.RequestParam(required = false) String day) {
        java.time.LocalDate d = day == null || day.isBlank() ? java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))
                : java.time.LocalDate.parse(day);
        java.util.List<com.callpilot.core.ClaimCheck.Result> results = new java.util.ArrayList<>();
        java.util.Map<java.util.UUID, java.util.List<com.callpilot.core.PostPrices.Check>> posts = new java.util.HashMap<>();
        for (com.callpilot.core.TradeCall c : store.callsOf(d)) {
            results.add(com.callpilot.core.ClaimCheck.of(c, store.ticks(c.id), store.claimPosts(c.id), settings));
            posts.put(c.id, store.postPrices(c.id));
        }
        return CheckPage.render(d, results, posts);
    }

    /** REPLAY of every saved day: every rule, 1 lot, saved prices after each post only; UNKNOWN when they were not saved. */
    @GetMapping(value = "/replay", produces = "text/html;charset=UTF-8")
    public String replay() {
        java.util.List<com.callpilot.core.Replay.CallReplay> all = new java.util.ArrayList<>();
        for (java.time.LocalDate d : store.tradeDays()) {
            for (com.callpilot.core.TradeCall c : store.callsOf(d)) {
                all.add(com.callpilot.core.Replay.of(c, store.ticks(c.id), store.claimPosts(c.id), settings));
            }
        }
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        return ReplayPage.render(today, com.callpilot.core.Replay.table(all, today), all);
    }

    @GetMapping(value = "/", produces = "text/html;charset=UTF-8")
    public String dashboard() {
        java.time.LocalDate rulesFrom = store.rulesFrom();
        java.util.List<com.callpilot.core.TradeCall> finished = store.finishedOptionCalls();
        return DashboardPage.render(engine.snapshot(), store.latestPosts(30), store.latestMessages(), Instant.now(), health.lines(),
                com.callpilot.core.LotComparison.of(finished, settings, rulesFrom),
                store.claimsOf(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"))),
                new DashboardPage.Periods(rulesFrom, store.accountResults(),
                        rulesFrom == null ? null : com.callpilot.core.RealMoneyLine.of(finished, settings, rulesFrom)),
                new DashboardPage.Extra(com.callpilot.core.DeletedCalls.of(store.deletedCalls()),
                        com.callpilot.core.ChannelReader.callsByDay(store.postsBefore(com.callpilot.core.TradingEngine.CHANNEL_LIVE_FROM),
                                java.time.ZoneId.of("Asia/Kolkata")), store.safeLockFrom(), store.accountResults()));
    }
}
