package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The 15:35 summary (owner, 28 Dec 2026): once per trading day, also without trades; late after a missed 15:35. */
class DailySummaryTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 28);
    private static final Set<LocalDate> HOLIDAYS = Set.of(LocalDate.of(2026, 12, 25));
    private static final Instant T = Instant.parse("2026-12-28T04:20:00Z");

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    @Test
    void dueOncePerTradingDayFrom1535() {
        assertEquals(DAY, DailySummary.due(LocalDateTime.of(2026, 12, 28, 15, 35), null, HOLIDAYS));
        assertNull(DailySummary.due(LocalDateTime.of(2026, 12, 28, 15, 36), DAY, HOLIDAYS));
        // Before 15:35 the previous trading day is the one due: after a missed day it is sent at the next start.
        assertEquals(DAY, DailySummary.due(LocalDateTime.of(2026, 12, 29, 9, 0), LocalDate.of(2026, 12, 24), HOLIDAYS));
        assertNull(DailySummary.due(LocalDateTime.of(2026, 12, 29, 15, 34), DAY, HOLIDAYS));
        // Over the Christmas holiday and the weekend.
        assertEquals(LocalDate.of(2026, 12, 24), DailySummary.due(LocalDateTime.of(2026, 12, 28, 9, 0), null, HOLIDAYS));
        assertEquals(LocalDate.of(2027, 1, 1), DailySummary.due(LocalDateTime.of(2027, 1, 3, 12, 0), null, HOLIDAYS));
    }

    @Test
    void lateWhenSentAfterTheDaysClose() {
        assertFalse(DailySummary.late(DAY, LocalDateTime.of(2026, 12, 28, 15, 35, 20)));
        assertTrue(DailySummary.late(DAY, LocalDateTime.of(2026, 12, 29, 8, 50)));
    }

    private static TradeCall call(String name, boolean watch, String buy, String sl, String sell, String... targets) {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = name;
        c.watchOnly = watch;
        c.tradeDate = DAY;
        List<BigDecimal> t = new ArrayList<>();
        for (String s : targets) {
            t.add(bd(s));
        }
        c.positions.add(Position.open(true, ExitRule.T1, 65, bd(buy), bd(sl), t, BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, DAY));
        for (ExitRule r : ExitRule.values()) {
            c.positions.add(Position.open(false, r, 65, bd(buy), bd(sl), t, BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, DAY));
        }
        for (Position p : c.positions) {
            p.sell(65, bd(sell), "Target 1", T);
        }
        c.status = TradeCall.Status.CLOSED;
        return c;
    }

    @Test
    void thatDaysTwoTradesWithTheChannelsClaimsRulesAndSkippedPosts() {
        TradeCall ce = call("NIFTY 25250 CE", false, "89.65", "60", "105", "105", "120");
        TradeCall pe = call("NIFTY 25200 PE", false, "60.25", "35", "70", "70", "85", "100");
        TradeCall watched = call("TATASTEEL", true, "150", "140", "160", "160");
        BigDecimal net = ce.main().net().add(pe.main().net());
        String text = DailySummary.text(DAY, LocalDateTime.of(2026, 12, 28, 15, 35), false, List.of(ce, pe, watched),
                Map.of(ce.id, new DailySummary.ClaimRange(bd("85"), bd("106")),
                        pe.id, new DailySummary.ClaimRange(bd("60"), bd("80"))),
                List.of(new DailySummary.Skipped("WATCH ONLY", "Stock calls are not traded"),
                        new DailySummary.Skipped("REFUSED", "commodity calls are not followed"),
                        new DailySummary.Skipped("REFUSED", "commodity calls are not followed")),
                bd("16510.87"));
        assertTrue(text.startsWith("CallPilot summary, Mon 28 Dec 2026 (paper trading)\nAccount trades: 2\n"), text);
        assertTrue(text.contains("- NIFTY 25250 CE: bought ₹89.65, sold ₹105.00 (Target 1), +" + TradingEngine.rupees(ce.main().net())
                + " · channel claimed 85 to 106"), text);
        assertTrue(text.contains("Today after charges: +" + TradingEngine.rupees(net) + " · account total ₹16,510.87"), text);
        // (105 - 89.65) + (70 - 60.25) = 25.1 points; claimed 21 + 20 = 41.
        assertTrue(text.contains("Ours against the channel's claims (2 trades): 25.1 points against 41 (61%)"), text);
        assertTrue(text.contains("Exit rules today (all bought calls, after charges):\n- T1: "), text);
        assertTrue(text.contains("- LOCK: ") && text.contains("(3)"), text);
        assertTrue(text.contains("Watch only: 1 · refused posts: 2"), text);
        assertTrue(text.contains("- REFUSED: commodity calls are not followed (2x)"), text);
        assertFalse(text.contains("LATE"));
    }

    @Test
    void sentAlsoWithoutTradesAndMarkedLate() {
        String text = DailySummary.text(DAY, LocalDateTime.of(2026, 12, 29, 8, 50), true, List.of(), Map.of(), List.of(),
                bd("15000"));
        assertEquals("CallPilot summary, Mon 28 Dec 2026 (paper trading)\nLATE: the app was off at 15:35. Sent 29 Dec 08:50."
                + "\nNo account trades today.\nToday after charges: ₹0.00 · account total ₹15,000.00"
                + "\nExit rules: no finished calls today.\nWatch only: 0 · refused posts: 0", text);
    }

    @Test
    void anUnreliableTradeIsShownButLeftOut() {
        TradeCall ce = call("NIFTY 25250 CE", false, "89.65", "60", "105", "105", "120");
        ce.unreliable = true;
        String text = DailySummary.text(DAY, LocalDateTime.of(2026, 12, 28, 15, 35), false, List.of(ce), Map.of(),
                List.of(), bd("15000"));
        assertTrue(text.contains("UNRELIABLE, left out"), text);
        assertTrue(text.contains("Today after charges: ₹0.00"), text);
        assertTrue(text.contains("Exit rules: no finished calls today."), text);
    }
}
