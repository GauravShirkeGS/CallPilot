package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The "real money rules" line: 1 lot, 2,100 a trade and a day, 3 a day, 1 open trade, stop for good at 10,500. */
class RealMoneyLineTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate FROM = LocalDate.of(2026, 12, 30);
    private final Settings settings = PaperRulesTest.paperRules();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Instant at(LocalDate day, int h, int m) {
        return ZonedDateTime.of(day.getYear(), day.getMonthValue(), day.getDayOfMonth(), h, m, 0, 0, IST).toInstant();
    }

    /** A finished NIFTY call, entry (plain) and stop loss as given, lots of 65, its T1 test bought and sold. */
    private static TradeCall call(LocalDate day, String entry, String sl, String buy, String sell, int h1, int m1, int h2, int m2) {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY" + entry;
        c.contract = new Contract("NIFTY", bd("25200"), OptionType.PE, day, 65, "NFO", "1", "X");
        c.tradeDate = day;
        c.entry = bd(entry);
        c.stopLoss = bd(sl);
        c.rule = ExitRule.T1;
        c.status = TradeCall.Status.CLOSED;
        c.boughtAt = at(day, h1, m1);
        List<Position> all = new ArrayList<>();
        all.add(Position.open(true, ExitRule.T1, 65, bd(buy), bd(sl), List.of(bd("1000")), BigDecimal.ZERO, 65,
                Charges.Kind.NSE_OPTION, day));
        for (ExitRule r : ExitRule.values()) {
            all.add(Position.open(false, r, 65, bd(buy), bd(sl), List.of(bd("1000")), BigDecimal.ZERO, 65,
                    Charges.Kind.NSE_OPTION, day));
        }
        all.forEach(p -> p.sell(65, bd(sell), "x", at(day, h2, m2)));
        c.positions.addAll(all);
        return c;
    }

    private static List<String> why(RealMoneyLine.Result r) {
        return r.rows().stream().map(row -> row.taken() ? "taken" : row.why()).toList();
    }

    @Test
    void theRealMoneyLimitsSkipCalls() {
        List<TradeCall> calls = List.of(
                call(FROM.minusDays(1), "60", "50", "60", "70", 9, 30, 9, 40),      // before the change: not used
                call(FROM, "65", "30", "65", "70", 9, 30, 9, 40),                   // 35 x 65 = 2,275 > 2,100
                call(FROM, "60", "40", "60", "45", 9, 45, 10, 0),                   // loses 975 + charges
                call(FROM, "60", "50", "60", "65", 9, 50, 10, 5),                   // a trade was still open
                call(FROM, "60", "45", "60", "46", 10, 10, 10, 20),                 // 975 risk fits 1,070; loses ~960
                call(FROM, "60", "50", "60", "65", 10, 30, 10, 40));                // 650 risk, but ~110 left today
        RealMoneyLine.Result r = RealMoneyLine.of(calls, settings, FROM);
        List<String> why = why(r);
        assertEquals(5, why.size());
        assertTrue(why.get(0).startsWith("1 lot risks ₹2,275.00"), why.get(0));
        assertEquals("taken", why.get(1));
        assertEquals("a trade was still open", why.get(2));
        assertEquals("taken", why.get(3));
        assertTrue(why.get(4).startsWith("only ₹1") && why.get(4).endsWith("left of that day's loss limit"), why.get(4));
        assertEquals(2, r.trades());
        assertEquals(0, r.biggestFall().compareTo(r.total().negate()));
        assertNull(r.stoppedOn());
    }

    @Test
    void atMost3TradesADay() {
        List<TradeCall> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            calls.add(call(FROM, "60", "50", "60", "70", 9 + i, 0, 9 + i, 30));
        }
        assertEquals(List.of("taken", "taken", "taken", "3 trades already that day"), why(RealMoneyLine.of(calls, settings, FROM)));
    }

    @Test
    void stopsForGoodAt10500() {
        List<TradeCall> calls = new ArrayList<>();
        for (int d = 0; d < 6; d++) {
            calls.add(call(FROM.plusDays(d), "60", "30", "60", "30", 10, 0, 10, 30)); // about -1,990 a day
        }
        RealMoneyLine.Result r = RealMoneyLine.of(calls, settings, FROM);
        assertEquals(FROM.plusDays(2), r.stoppedOn()); // 15,000 - 3 x 1,990 = 9,030
        assertEquals(3, r.trades());
        assertTrue(why(r).get(3).startsWith("stopped on 2027-01-01"), why(r).get(3));
        assertEquals(0, r.biggestFall().compareTo(r.total().negate()));
    }
}
