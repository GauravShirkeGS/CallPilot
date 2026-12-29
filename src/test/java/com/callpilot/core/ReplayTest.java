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
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** REPLAY on saved prices after each post, 1 lot each; UNKNOWN when the prices a rule needs were not saved. */
class ReplayTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 29);
    private final Settings settings = Settings.builder().build();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Instant at(int h, int m, int s) {
        return ZonedDateTime.of(2026, 12, 29, h, m, s, 0, IST).toInstant();
    }

    private static ClaimCheck.Tick t(int h, int m, int s, String p) {
        return new ClaimCheck.Tick(at(h, m, s), bd(p));
    }

    private static ClaimCheck.Post said(int h, int m, int s, String what) {
        return new ClaimCheck.Post(at(h, m, s), what, null, null, null, null, false, false);
    }

    private static TradeCall call(String entry, String entryHigh, boolean above, String sl, Instant posted, String... targets) {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY" + entry;
        c.contract = new Contract("NIFTY", bd("25400"), OptionType.CE, DAY, 65, "NFO", "1", c.symbol);
        c.tradeDate = DAY;
        c.entry = bd(entry);
        c.entryHigh = entryHigh == null ? null : bd(entryHigh);
        c.entryAbove = above;
        c.stopLoss = bd(sl);
        c.targets = new ArrayList<>(java.util.Arrays.stream(targets).map(BigDecimal::new).toList());
        c.target = c.targets.get(0);
        c.postedAt = posted;
        c.createdAt = posted;
        return c;
    }

    private static Map<String, Replay.Outcome> byRule(Replay.CallReplay r) {
        return r.outcomes().stream().collect(Collectors.toMap(Replay.Outcome::rule, o -> o));
    }

    /** NIFTY 25400 CE of 29 Dec: buy 55 ++, SL 30, targets 65 / 80 / 100; "Not active" at 10:03:53. */
    private static TradeCall ce() {
        return call("55", null, true, "30", at(10, 0, 54), "65", "80", "100");
    }

    private static final List<ClaimCheck.Tick> CE_TAPE = List.of(t(10, 0, 55, "56.10"), t(10, 2, 0, "56.95"),
            t(10, 3, 30, "53"), t(10, 5, 0, "47"), t(10, 15, 51, "29.50"), t(15, 10, 0, "12"));

    @Test
    void withPricesFromThePostEveryRuleIsReplayed() {
        Replay.CallReplay r = Replay.of(ce(), CE_TAPE, List.of(said(10, 2, 1, "wait for active"), said(10, 3, 53, "not active")),
                settings);
        Map<String, Replay.Outcome> o = byRule(r);
        assertEquals(Replay.Kind.BOUGHT, o.get("T1").kind());
        assertTrue(o.get("T1").detail().contains("sold ₹29.50 (Stop loss)"), o.get("T1").detail());
        // Own stop 1x: 56.10 - 8.90 = 47.20; 47 sells it.
        assertTrue(o.get("OWN_SL_1").detail().contains("sold ₹47.00"), o.get("OWN_SL_1").detail());
        // With the NOT ACTIVE exit: sold at the live price when it was posted (53).
        Replay.Outcome na = o.get(Replay.T1_NOT_ACTIVE);
        assertTrue(na.detail().contains("sold ₹53.00 (Channel: NOT ACTIVE)"), na.detail());
        assertTrue(na.net().compareTo(o.get("T1").net()) > 0);
        assertEquals(Replay.Kind.NOT_BOUGHT, o.get("ENTRY_ACTIVE").kind());
        assertEquals("no ACTIVE post", o.get("ENTRY_ACTIVE").detail());
        assertEquals(Replay.Kind.NOT_BOUGHT, o.get("ENTRY_CROSS").kind()); // it fell below 55 but never came back
    }

    @Test
    void slUpdateWhatIfFollowsItFromItsTime() {
        TradeCall c = ce();
        c.slUpdateTo = bd("50");
        c.slUpdateAt = at(10, 2, 30);
        Replay.Outcome o = byRule(Replay.of(c, CE_TAPE, List.of(), settings)).get(Replay.T1_SL_UPDATE);
        assertTrue(o.detail().startsWith("bought ₹56.10, sold ₹47.00 (Raised stop); stop moved to ₹50.00"), o.detail());
    }

    @Test
    void entryTestsBuyFromTheirOwnEntries() {
        List<ClaimCheck.Tick> tape = List.of(t(10, 0, 55, "56.10"), t(10, 1, 0, "54"), t(10, 2, 0, "55.50"),
                t(10, 4, 0, "56"), t(10, 9, 0, "65"));
        Replay.CallReplay r = Replay.of(ce(), tape, List.of(said(10, 3, 0, "active")), settings);
        Map<String, Replay.Outcome> o = byRule(r);
        assertTrue(o.get("ENTRY_CROSS").detail().startsWith("bought ₹55.50, sold ₹65.00"), o.get("ENTRY_CROSS").detail());
        // At 10:03 the live price was 55.50 (the last saved one): inside the entry.
        assertTrue(o.get("ENTRY_ACTIVE").detail().startsWith("bought ₹55.50"), o.get("ENTRY_ACTIVE").detail());
    }

    @Test
    void aTapeThatStartsAtTheBuyReplaysTheExitsButNotTheEntryTests() {
        // NIFTY 25350 PE of 29 Dec: posted 09:23:34, bought 09:28:08 at 64.20, tape from the buy.
        TradeCall pe = call("60", "65", false, "30", at(9, 23, 34), "80", "100", "120");
        pe.boughtAt = at(9, 28, 8);
        List<ClaimCheck.Tick> tape = List.of(t(9, 28, 8, "64.20"), t(9, 30, 0, "70.20"), t(9, 40, 50, "29.95"));
        Map<String, Replay.Outcome> o = byRule(Replay.of(pe, tape, List.of(said(9, 24, 36, "active")), settings));
        assertEquals(Replay.Kind.BOUGHT, o.get("T1").kind());
        assertTrue(o.get("T1").detail().startsWith("bought ₹64.20, sold ₹29.95"), o.get("T1").detail());
        assertEquals(Replay.Kind.BOUGHT, o.get("PROTECT_THIRD").kind()); // a third of the way is 69.48: stop to 64.20
        assertTrue(o.get("PROTECT_THIRD").detail().contains("sold ₹29.95 (Raised stop)"), o.get("PROTECT_THIRD").detail());
        assertEquals(Replay.Kind.UNKNOWN, o.get("ENTRY_ACTIVE").kind());
        assertEquals(Replay.Kind.UNKNOWN, o.get("ENTRY_CROSS").kind());
        assertNull(o.get("ENTRY_CROSS").net());
    }

    @Test
    void withoutSavedPricesEverythingIsUnknownAndNotCounted() {
        TradeCall old = call("60", null, true, "45", at(9, 50, 43), "70", "85", "100");
        Replay.CallReplay r = Replay.of(old, List.of(), List.of(), settings);
        assertTrue(r.outcomes().stream().filter(x -> !x.rule().equals(Replay.T1_SL_UPDATE))
                .allMatch(x -> x.kind() == Replay.Kind.UNKNOWN));
        Replay.CallReplay ce = Replay.of(ce(), CE_TAPE, List.of(), settings);
        List<Replay.Line> table = Replay.table(List.of(r, ce), DAY);
        Replay.Line t1 = table.get(0);
        assertEquals("T1", t1.rule());
        assertEquals(1, t1.todayBought());
        assertEquals(1, t1.todayUnknown());
        assertEquals(2, t1.calls());
        assertEquals(0, byRule(ce).get("T1").net().compareTo(t1.today()));
        assertEquals(Replay.rules().size(), table.size());
    }
}
