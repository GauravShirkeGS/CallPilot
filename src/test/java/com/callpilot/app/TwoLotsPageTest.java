package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.Charges;
import com.callpilot.core.ExitRule;
import com.callpilot.core.Position;
import com.callpilot.core.RuleReport;
import com.callpilot.core.Settings;
import com.callpilot.core.Tag;
import com.callpilot.core.TradeCall;
import com.callpilot.core.TradingEngine;
import com.callpilot.core.TwoLots;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The dashboard's 2-lot section is display only and marks calls over the risk limit or beyond the capital. */
class TwoLotsPageTest {
    @Test
    void theSectionShowsBothGroupsAndMarksCalls() {
        LocalDate day = LocalDate.of(2026, 12, 28);
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY 25250 CE";
        c.tradeDate = day;
        c.rule = ExitRule.T1;
        c.riskBudget = new BigDecimal("1950");
        c.status = TradeCall.Status.CLOSED;
        c.positions.add(Position.open(true, ExitRule.T1, 65, new BigDecimal("89.65"), new BigDecimal("60"),
                List.of(new BigDecimal("105")), BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, day));
        for (ExitRule r : ExitRule.values()) {
            c.positions.add(Position.open(false, r, 65, new BigDecimal("89.65"), new BigDecimal("60"),
                    List.of(new BigDecimal("105")), BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, day));
        }
        c.positions.forEach(p -> p.sell(65, new BigDecimal("105"), "Target 1", Instant.parse("2026-12-28T04:15:00Z")));
        TwoLots.Report report = TwoLots.of(List.of(c), Settings.builder().build());

        Map<Tag, RuleReport.Stats> byTag = new LinkedHashMap<>();
        TradingEngine.Account account = new TradingEngine.Account("SMALL", new BigDecimal("15000"), new BigDecimal("15000"),
                new BigDecimal("15000"), BigDecimal.ZERO, new BigDecimal("10500"), false);
        TradingEngine.Snapshot s = new TradingEngine.Snapshot(false, true, BigDecimal.ZERO, new BigDecimal("2100"), 0, 3,
                List.of(), account, RuleReport.of(List.of(), r -> true), byTag, RuleReport.of(List.of(), r -> true));
        String html = DashboardPage.render(s, List.of(), List.of(), Instant.parse("2026-12-28T10:00:00Z"),
                List.of("Reader: OK"), report, Map.of());
        int section = html.indexOf("2 lots instead of 1 (display only)");
        assertTrue(section > html.indexOf("My account") && section < html.indexOf("All channel calls"), html);
        assertTrue(html.contains("Within the risk limit: trades"));
        assertTrue(html.contains("NIFTY 25250 CE <small>2026-12-28</small>"));
        assertTrue(html.contains("₹3,900.00") && html.contains("over the risk limit"));
        assertTrue(html.contains("<h2>Health</h2>") && html.contains("Reader: OK"));
    }

    @Test
    void theTradesTableShowsTheCallsDetailsAndTheChannelsClaim() {
        LocalDate day = LocalDate.of(2026, 12, 28);
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY 25200 PE";
        c.tradeDate = day;
        c.rule = ExitRule.T1;
        c.entry = new BigDecimal("60");
        c.stopLoss = new BigDecimal("35");
        c.target = new BigDecimal("70");
        c.targets = List.of(new BigDecimal("70"));
        c.status = TradeCall.Status.CLOSED;
        c.postedAt = Instant.parse("2026-12-28T04:20:42Z");
        c.boughtAt = Instant.parse("2026-12-28T04:21:00Z");
        c.minutesToEntry = new BigDecimal("0.30");
        c.highAfterBuy = new BigDecimal("80.6");
        c.lowAfterBuy = new BigDecimal("59.5");
        Position m = Position.open(true, ExitRule.T1, 65, new BigDecimal("60.25"), new BigDecimal("35"),
                List.of(new BigDecimal("70")), BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, day);
        m.sell(65, new BigDecimal("70"), "Target 1", Instant.parse("2026-12-28T04:28:18Z"));
        c.positions.add(m);
        TradingEngine.Account account = new TradingEngine.Account("SMALL", new BigDecimal("15000"), new BigDecimal("15000"),
                new BigDecimal("15000"), BigDecimal.ZERO, new BigDecimal("10500"), false);
        TradingEngine.Snapshot s = new TradingEngine.Snapshot(false, false, BigDecimal.ZERO, new BigDecimal("2100"), 1, 3,
                List.of(c), account, RuleReport.of(List.of(), r -> true), new LinkedHashMap<>(), RuleReport.of(List.of(), r -> true));
        String html = DashboardPage.render(s, List.of(), List.of(), Instant.parse("2026-12-28T10:00:00Z"), List.of(), null,
                Map.of(c.id, new com.callpilot.core.DailySummary.ClaimRange(new BigDecimal("60"), new BigDecimal("80"))));
        assertTrue(html.contains("posted 09:50:42 · bought 09:51:00 (0.3 min) · sold 09:58:18 at ₹70.00 · "
                + "high ₹80.60, low ₹59.50 · channel claimed 60 to 80"), html);
    }
}
