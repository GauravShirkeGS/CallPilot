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
                List.of("Reader: OK"), report);
        int section = html.indexOf("2 lots instead of 1 (display only)");
        assertTrue(section > html.indexOf("My account") && section < html.indexOf("All channel calls"), html);
        assertTrue(html.contains("Within the risk limit: trades"));
        assertTrue(html.contains("NIFTY 25250 CE <small>2026-12-28</small>"));
        assertTrue(html.contains("₹3,900.00") && html.contains("over the risk limit"));
        assertTrue(html.contains("<h2>Health</h2>") && html.contains("Reader: OK"));
    }
}
