package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.Charges;
import com.callpilot.core.Contract;
import com.callpilot.core.DailySummary;
import com.callpilot.core.ExitRule;
import com.callpilot.core.LotComparison;
import com.callpilot.core.OptionType;
import com.callpilot.core.Position;
import com.callpilot.core.RuleReport;
import com.callpilot.core.Settings;
import com.callpilot.core.TradeCall;
import com.callpilot.core.TradingEngine;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The dashboard's lot comparison and call details. Display only. */
class LotComparisonPageTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 28);

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    /** A finished NIFTY option call of 1 lot of 65; mainSell lets the account's own sale differ from T1's. */
    private static TradeCall call(boolean watch, String buy, String t1Sell, String mainSell, String risk) {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY29DEC2625250CE";
        c.contract = new Contract("NIFTY", bd("25250"), OptionType.CE, LocalDate.of(2026, 12, 29), 65, "NFO", "1", "X");
        c.tradeDate = DAY;
        c.rule = ExitRule.T1;
        c.riskBudget = bd(risk);
        c.watchOnly = watch;
        c.status = TradeCall.Status.CLOSED;
        c.boughtAt = Instant.parse("2026-12-28T04:08:00Z");
        Instant closed = Instant.parse("2026-12-28T04:15:00Z");
        Position m = Position.open(true, ExitRule.T1, 65, bd(buy), bd("60"), List.of(bd("105")), BigDecimal.ZERO, 65,
                Charges.Kind.NSE_OPTION, DAY);
        m.sell(65, bd(mainSell), "Target 1", closed);
        c.positions.add(m);
        for (ExitRule r : ExitRule.values()) {
            Position p = Position.open(false, r, 65, bd(buy), bd("60"), List.of(bd("105")), BigDecimal.ZERO, 65,
                    Charges.Kind.NSE_OPTION, DAY);
            p.sell(65, bd(t1Sell), "Target 1", closed);
            c.positions.add(p);
        }
        return c;
    }

    private static String page(LotComparison.Report report, List<TradeCall> calls,
                               Map<UUID, DailySummary.ClaimRange> claims) {
        TradingEngine.Account account = new TradingEngine.Account("SMALL", bd("15000"), bd("15000"), bd("15000"),
                BigDecimal.ZERO, bd("10500"), false, true);
        TradingEngine.Snapshot s = new TradingEngine.Snapshot(false, true, BigDecimal.ZERO, bd("2100"), 0, 3, calls, account,
                RuleReport.of(List.of(), r -> true), new LinkedHashMap<>(), RuleReport.of(List.of(), r -> true));
        return DashboardPage.render(s, List.of(), List.of(), Instant.parse("2026-12-28T10:00:00Z"), List.of("Reader: OK"),
                report, claims);
    }

    @Test
    void bothTablesWithTheCheckTheLabelsAndTheNotes() {
        TradeCall mine = call(false, "89.65", "105", "105", "1950");
        TradeCall watched = call(true, "60.25", "70", "70", "1703");
        String html = page(LotComparison.of(List.of(mine, watched), Settings.builder().build()), List.of(), Map.of());
        int section = html.indexOf("Lot sizes compared (display only)");
        int a = html.indexOf("<h3>My account's trades</h3>");
        int all = html.indexOf("<h3>All channel calls <small>not possible with the account's 1-trade and 3-a-day limits</small></h3>");
        assertTrue(section > html.indexOf("<h2>All channel calls</h2>") && a > section && all > a, html);
        assertTrue(html.contains("Check: column (a) matches the account's real result on option trades"));
        assertFalse(html.contains("WARNING: column (a)"));
        assertTrue(html.contains("Too few trades to decide (1 of at least 20)"));
        assertTrue(html.contains("Too few trades to decide (2 of at least 20)"));
        assertTrue(html.contains("The daily loss limit is not applied in these columns."));
        assertTrue(html.contains("(c) Fits purse and risk limit") && html.contains("Lowest balance")
                && html.contains("Biggest single loss") && html.contains("Biggest fall"));
        assertTrue(html.contains("<small>watch only</small>"));
        assertTrue(html.contains("<h2>Health</h2>") && html.contains("Reader: OK"));
    }

    @Test
    void aMismatchShowsAWarningAndUnreliableTradesAreCounted() {
        TradeCall byHand = call(false, "89.65", "105", "95", "1950"); // the account sold at 95, T1 at 105
        TradeCall bad = call(false, "89.65", "105", "105", "1950");
        bad.unreliable = true;
        String html = page(LotComparison.of(List.of(byHand, bad), Settings.builder().build()), List.of(), Map.of());
        assertTrue(html.contains("WARNING: column (a)"), html);
        assertTrue(html.contains("1 UNRELIABLE trade left out."));
    }

    @Test
    void theTradesTableShowsTheCallsDetailsAndTheChannelsClaim() {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY 25200 PE";
        c.tradeDate = DAY;
        c.rule = ExitRule.T1;
        c.entry = bd("60");
        c.stopLoss = bd("35");
        c.target = bd("70");
        c.targets = List.of(bd("70"));
        c.status = TradeCall.Status.CLOSED;
        c.postedAt = Instant.parse("2026-12-28T04:20:42Z");
        c.boughtAt = Instant.parse("2026-12-28T04:21:00Z");
        c.minutesToEntry = bd("0.30");
        c.highAfterBuy = bd("80.6");
        c.lowAfterBuy = bd("59.5");
        Position m = Position.open(true, ExitRule.T1, 65, bd("60.25"), bd("35"), List.of(bd("70")), BigDecimal.ZERO, 65,
                Charges.Kind.NSE_OPTION, DAY);
        m.sell(65, bd("70"), "Target 1", Instant.parse("2026-12-28T04:28:18Z"));
        c.positions.add(m);
        String html = page(null, List.of(c), Map.of(c.id, new DailySummary.ClaimRange(bd("60"), bd("80"))));
        assertTrue(html.contains("posted 09:50:42 · bought 09:51:00 (0.3 min) · sold 09:58:18 at ₹70.00 · "
                + "high ₹80.60, low ₹59.50 · channel claimed 60 to 80"), html);
    }
}
