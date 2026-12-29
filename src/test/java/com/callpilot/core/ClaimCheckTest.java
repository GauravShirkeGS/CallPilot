package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

/** The channel's claims against our own saved prices after the post: YES, NO, or UNKNOWN when prices were not saved. */
class ClaimCheckTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 29);
    private final Settings settings = Settings.builder().build();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Instant at(int h, int m, int s) {
        return ZonedDateTime.of(2026, 12, 29, h, m, s, 0, IST).toInstant();
    }

    /** NIFTY 25350 PE of 29 Dec: buy 60 - 65 ++, SL 30, targets 80 / 100 / 120, posted 09:23:34. */
    private static TradeCall call() {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.symbol = "NIFTY29DEC2625350PE";
        c.contract = new Contract("NIFTY", bd("25350"), OptionType.PE, DAY, 65, "NFO", "1", c.symbol);
        c.tradeDate = DAY;
        c.entry = bd("60");
        c.entryHigh = bd("65");
        c.stopLoss = bd("30");
        c.target = bd("80");
        c.targets = new ArrayList<>(List.of(bd("80"), bd("100"), bd("120")));
        c.postedAt = at(9, 23, 34);
        c.createdAt = c.postedAt;
        return c;
    }

    private static ClaimCheck.Tick t(int h, int m, int s, String p) {
        return new ClaimCheck.Tick(at(h, m, s), bd(p));
    }

    private static ClaimCheck.Post move(int h, int m, String from, String to) {
        return new ClaimCheck.Post(at(h, m, 0), from + " to " + to, null, bd(from), bd(to), null, false, false);
    }

    @Test
    void thatDaysTapeStartedAtTheBuySoTheClaimsAreUnknown() {
        // 29 Dec: the tape started at the buy, 09:28:08, more than a minute after the post. High 70.20.
        List<ClaimCheck.Tick> tape = List.of(t(9, 28, 8, "64.20"), t(9, 30, 0, "70.20"), t(9, 40, 50, "29.50"));
        List<ClaimCheck.Post> posts = List.of(
                new ClaimCheck.Post(at(9, 26, 10), "1st target done", null, null, null, 1, false, false),
                move(9, 26, "60", "90"));
        ClaimCheck.Result r = ClaimCheck.of(call(), tape, posts, settings);
        assertFalse(r.covered());
        assertEquals(ClaimCheck.Verdict.YES, r.entryAvailable()); // 64.20 is inside the entry
        assertEquals(ClaimCheck.Verdict.UNKNOWN, r.claims().get(0).verdict()); // no prices saved before 09:26:10
        assertEquals(ClaimCheck.Verdict.UNKNOWN, r.claims().get(1).verdict());
    }

    @Test
    void withPricesFromThePostTheClaimsAreYesOrNo() {
        List<ClaimCheck.Tick> tape = List.of(t(9, 23, 40, "66"), t(9, 24, 0, "61"), t(9, 25, 0, "72"), t(9, 26, 0, "81"),
                t(9, 30, 0, "70"));
        List<ClaimCheck.Post> posts = List.of(
                new ClaimCheck.Post(at(9, 26, 30), "1st target done", null, null, null, 1, false, false),
                new ClaimCheck.Post(at(9, 26, 40), "2nd target done", null, null, null, 2, false, false),
                move(9, 27, "60", "90"),
                move(9, 28, "61", "81"),
                new ClaimCheck.Post(at(9, 31, 0), "SL hit", null, null, null, null, false, true),
                new ClaimCheck.Post(at(9, 31, 0), "price 81", bd("81"), null, null, null, false, false));
        ClaimCheck.Result r = ClaimCheck.of(call(), tape, posts, settings);
        assertTrue(r.covered());
        assertEquals(ClaimCheck.Verdict.YES, r.entryAvailable());
        assertEquals(List.of(ClaimCheck.Verdict.YES, ClaimCheck.Verdict.NO, ClaimCheck.Verdict.NO, ClaimCheck.Verdict.YES,
                ClaimCheck.Verdict.NO, ClaimCheck.Verdict.YES), r.claims().stream().map(ClaimCheck.Line::verdict).toList());
    }

    @Test
    void pricesBeforeThePostAreNeverUsed() {
        List<ClaimCheck.Tick> tape = List.of(t(9, 20, 0, "62"), t(9, 23, 50, "70"), t(9, 40, 0, "71"));
        ClaimCheck.Result r = ClaimCheck.of(call(), tape, List.of(), settings);
        assertTrue(r.covered());
        assertEquals(ClaimCheck.Verdict.NO, r.entryAvailable()); // 62 was before the post
    }

    @Test
    void noPricesAtAllIsUnknown() {
        ClaimCheck.Result r = ClaimCheck.of(call(), List.of(), List.of(move(9, 26, "60", "90")), settings);
        assertEquals(ClaimCheck.Verdict.UNKNOWN, r.entryAvailable());
        assertEquals(ClaimCheck.Verdict.UNKNOWN, r.claims().get(0).verdict());
    }
}
