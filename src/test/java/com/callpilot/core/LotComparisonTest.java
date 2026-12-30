package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.LotComparison.Column;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Lot sizes compared (owner, 29 Dec 2026), display only: (a) 1 lot, (b) 2 lots, (c) as many as fit the purse and the
 * ₹2,100 risk limit, (d) as many as the purse buys; each from ₹15,000 with its own balance, at T1's prices.
 */
class LotComparisonTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 28);
    private final Settings settings = Settings.builder().build();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Instant at(int h, int m) {
        return ZonedDateTime.of(2026, 12, 28, h, m, 0, 0, IST).toInstant();
    }

    /** A finished NIFTY option call, 1 lot of 65, bought and closed at the given times. risk: its 1-lot risk. */
    private static TradeCall call(boolean watch, String buy, String sell, String risk, Instant bought, Instant closed) {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY " + buy;
        c.contract = new Contract("NIFTY", bd("25200"), OptionType.PE, LocalDate.of(2026, 12, 29), 65, "NFO", "1", "X");
        c.tradeDate = DAY;
        c.rule = ExitRule.T1;
        c.riskBudget = bd(risk);
        c.watchOnly = watch;
        c.status = TradeCall.Status.CLOSED;
        c.boughtAt = bought;
        List<Position> all = new ArrayList<>();
        all.add(Position.open(true, ExitRule.T1, 65, bd(buy), bd("1"), List.of(bd("1000")), BigDecimal.ZERO, 65,
                Charges.Kind.NSE_OPTION, DAY));
        for (ExitRule r : ExitRule.values()) {
            all.add(Position.open(false, r, 65, bd(buy), bd("1"), List.of(bd("1000")), BigDecimal.ZERO, 65,
                    Charges.Kind.NSE_OPTION, DAY));
        }
        all.forEach(p -> p.sell(65, bd(sell), "Target 1", closed));
        c.positions.addAll(all);
        return c;
    }

    private static Position t1(TradeCall c) {
        return c.positions.stream().filter(p -> !p.main && p.rule == ExitRule.T1).findFirst().orElseThrow();
    }

    private static BigDecimal net(TradeCall c, int lots) {
        return LotComparison.netWith(t1(c), lots * 65, DAY);
    }

    private static void assertMoney(BigDecimal expected, BigDecimal actual) {
        assertEquals(0, expected.compareTo(actual), "expected " + expected + " but was " + actual);
    }

    private static List<Integer> lots(LotComparison.Table t, Column c) {
        return t.rows().stream().map(r -> r.cells().get(c).lots()).toList();
    }

    @Test
    void thatDaysTwoTradesInAllFourColumns() {
        TradeCall ce = call(false, "89.65", "105", "1950", at(9, 38), at(9, 45));
        TradeCall pe = call(false, "60.25", "70", "1703", at(9, 51), at(9, 58));
        LotComparison.Report r = LotComparison.of(List.of(pe, ce), settings);
        LotComparison.Table a = r.account();
        assertTrue(r.matches());
        assertMoney(ce.main().net().add(pe.main().net()), a.stats(Column.ONE).total());
        assertEquals(List.of(2, 2), lots(a, Column.TWO));
        assertMoney(net(ce, 2).add(net(pe, 2)), a.stats(Column.TWO).total());
        assertEquals(List.of(1, 1), lots(a, Column.FIT)); // 2 lots would risk ₹3,900 and ₹3,406
        // (d): 15,000 / 5,827.25 = 2 lots; then the purse is back at 15,000 (profit set aside): 15,000 / 3,916.25 = 3.
        assertEquals(List.of(2, 3), lots(a, Column.MAX));
        assertMoney(bd("15000").add(net(ce, 2)).add(net(pe, 3)), a.stats(Column.MAX).balance());
        assertTrue(a.tooFew());
    }

    @Test
    void columnAMatchesTheRealAccountExactlyAfterARealEngineRun() {
        Instant[] now = {at(10, 0)};
        Map<String, BigDecimal> market = new HashMap<>();
        PriceFeed feed = new PriceFeed() {
            public void watch(String s, BigDecimal reference) {}
            public void unwatch(String s) {}
            public Optional<BigDecimal> latest(String s) { return Optional.ofNullable(market.get(s)); }
            public boolean simulated() { return true; }
        };
        Clock clock = new Clock() {
            public ZoneId getZone() { return IST; }
            public Clock withZone(ZoneId z) { return this; }
            public Instant instant() { return now[0]; }
        };
        TradingEngineTest.MemoryStore store = new TradingEngineTest.MemoryStore();
        TradingEngine engine = new TradingEngine(settings, feed, store, (t, id) -> {}, clock, ChannelHandlerTest.contracts());
        engine.start();
        ChannelHandler channel = new ChannelHandler(engine, (t, id) -> {}, new ChannelHandlerTest.MemoryLog());
        market.put("S82700", bd("161"));
        channel.onPost(new ChannelPost(1, -100L, 1, null, "NEW", ChannelFormatsTest.POST_1, now[0]));
        now[0] = at(10, 5);
        market.put("S82700", bd("180"));
        engine.onPrices();
        market.put("S82700", bd("200")); // the comparison rules finish too
        engine.onPrices();
        now[0] = at(10, 20);
        market.put("S82500", bd("126"));
        channel.onPost(new ChannelPost(2, -100L, 2, null, "NEW", ChannelFormatsTest.POST_2, now[0]));
        now[0] = at(10, 30);
        market.put("S82500", bd("80")); // the stop loss: a loss this time
        engine.onPrices();

        LotComparison.Report r = LotComparison.of(store.saved, settings);
        BigDecimal real = engine.snapshot().realisedToday();
        assertTrue(real.signum() != 0);
        assertMoney(real, r.realAccountResult());
        assertMoney(real, r.account().stats(Column.ONE).total());
        assertTrue(r.matches());
    }

    @Test
    void aSaleThatDiffersFromT1IsCaughtByTheCheck() {
        TradeCall c = call(false, "89.65", "105", "1950", at(9, 38), at(9, 45));
        c.main().gross = bd("357.50"); // the account sold at 95.15 by hand
        assertFalse(LotComparison.of(List.of(c), settings).matches());
    }

    @Test
    void fromTheRulesChangeOnlyThe1LotTradesBeforeItAreChecked() {
        TradeCall before = call(false, "89.65", "105", "1950", at(9, 38), at(9, 45));
        TradeCall after = call(false, "60.25", "70", "1703", at(9, 51), at(9, 58));
        after.tradeDate = DAY.plusDays(2);
        // From the change the account bought 2 lots: its result no longer equals column (a).
        after.positions.set(0, Position.open(true, ExitRule.T1, 130, bd("60.25"), bd("1"), List.of(bd("1000")),
                BigDecimal.ZERO, 65, Charges.Kind.NSE_OPTION, after.tradeDate));
        after.main().sell(130, bd("70"), "Target 1", at(9, 58));
        assertFalse(LotComparison.of(List.of(before, after), settings).matches());
        LotComparison.Report r = LotComparison.of(List.of(before, after), settings, DAY.plusDays(1));
        assertTrue(r.matches());
        assertMoney(before.main().net(), r.realAccountResult());
    }

    @Test
    void callsThePurseOrTheRiskLimitCannotTake() {
        TradeCall costly = call(false, "300", "320", "1500", at(10, 0), at(10, 10)); // 1 lot costs 19,500
        TradeCall risky = call(false, "60", "70", "2500", at(10, 20), at(10, 30));   // 1 lot risks 2,500
        LotComparison.Table a = LotComparison.of(List.of(costly, risky), settings).account();
        for (Column col : Column.values()) {
            assertEquals(0, a.rows().get(0).cells().get(col).lots());
            assertTrue(a.rows().get(0).cells().get(col).skipped().startsWith("the purse (₹15,000.00) could not pay"));
        }
        assertEquals(1, a.rows().get(1).cells().get(Column.ONE).lots());
        assertEquals(0, a.rows().get(1).cells().get(Column.FIT).lots());
        assertEquals("1 lot risks ₹2,500.00, over the ₹2,100.00 limit", a.rows().get(1).cells().get(Column.FIT).skipped());
        assertEquals(2, a.stats(Column.FIT).skipped()); // the costly one and the risky one
        assertEquals(2, a.stats(Column.ONE).skipped() + a.stats(Column.ONE).trades());
    }

    @Test
    void moneyInAnOpenTradeIsNotSpentTwice() {
        TradeCall first = call(true, "60", "70", "1000", at(10, 0), at(10, 30));   // 1 lot costs 3,900
        TradeCall second = call(true, "60", "70", "1000", at(10, 10), at(10, 40)); // bought while the first is open
        LotComparison.Table all = LotComparison.of(List.of(first, second), settings).all();
        assertEquals(List.of(3, 0), lots(all, Column.MAX)); // 15,000 - 11,700 = 3,300 left: not even 1 lot
        assertEquals(List.of(2, 0), lots(all, Column.TWO)); // 15,000 - 7,800 = 7,200 left: not 2 lots
        assertEquals(List.of(1, 1), lots(all, Column.ONE));
    }

    @Test
    void biggestSingleLossBiggestFallAndLowestBalance() {
        TradeCall win = call(false, "60", "70", "1000", at(10, 0), at(10, 5));
        TradeCall loss1 = call(false, "60", "50", "1000", at(10, 10), at(10, 15));
        TradeCall loss2 = call(false, "60", "55", "1000", at(10, 20), at(10, 25));
        LotComparison.Stats s = LotComparison.of(List.of(win, loss1, loss2), settings).account().stats(Column.ONE);
        BigDecimal w = net(win, 1), l1 = net(loss1, 1), l2 = net(loss2, 1);
        assertMoney(w.add(l1).add(l2), s.total());
        assertMoney(l1, s.biggestLoss());
        assertMoney(l1.add(l2).negate(), s.biggestFall());
        assertMoney(bd("15000").add(w).add(l1).add(l2), s.lowestBalance());
        // (d) after the losses: the purse is the lower balance, so fewer lots.
        LotComparison.Table a = LotComparison.of(List.of(win, loss1, loss2), settings).account();
        assertEquals(3, lots(a, Column.MAX).get(1));
        assertEquals(3, lots(a, Column.MAX).get(2)); // 15,000 + gains - 3 lots' loss still buys 3 lots of 3,900
    }

    @Test
    void unreliableWatchOnlyStockAndUnfinishedCallsAreHandled() {
        TradeCall mine = call(false, "60", "70", "1000", at(10, 0), at(10, 5));
        TradeCall watched = call(true, "60", "70", "1000", at(10, 10), at(10, 15));
        TradeCall bad = call(false, "60", "70", "1000", at(10, 20), at(10, 25));
        bad.unreliable = true;
        TradeCall stock = call(false, "60", "70", "1000", at(10, 30), at(10, 35));
        stock.contract = null;
        TradeCall running = call(true, "60", "70", "1000", at(10, 40), at(10, 45));
        t1(running).openQuantity = 65;
        LotComparison.Report r = LotComparison.of(List.of(mine, watched, bad, stock, running), settings);
        assertEquals(List.of(mine), r.account().rows().stream().map(LotComparison.Row::call).toList());
        assertEquals(List.of(mine, watched), r.all().rows().stream().map(LotComparison.Row::call).toList());
        assertEquals(1, r.account().unreliableLeftOut());
        assertEquals(1, r.all().unreliableLeftOut());
        assertTrue(r.matches());
    }
}
