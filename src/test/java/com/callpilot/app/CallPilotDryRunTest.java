package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ChannelPost;
import com.callpilot.core.Contract;
import com.callpilot.core.ContractList;
import com.callpilot.core.OptionType;
import com.callpilot.core.Settings;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The dry run on the owner's four example posts, with a lot size of 20 and no other trade open. */
class CallPilotDryRunTest {
    private static final Instant T = ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, ZoneId.of("Asia/Kolkata")).toInstant();

    private static ContractList contracts() {
        List<Contract> list = new ArrayList<>();
        for (String strike : List.of("82700", "82500", "82400")) {
            list.add(new Contract("SENSEX", new BigDecimal(strike), OptionType.PE, LocalDate.of(2026, 12, 31), 20, "BFO",
                    "9" + strike, "SENSEX26DEC" + strike + "PE"));
        }
        return new ContractList(LocalDate.of(2026, 12, 28), list);
    }

    private static List<ChannelPost> posts(String... texts) {
        List<ChannelPost> posts = new ArrayList<>();
        for (int i = 0; i < texts.length; i++) {
            posts.add(new ChannelPost(i + 1, -100, 100 + i, null, "NEW", texts[i], T.plusSeconds(i)));
        }
        return posts;
    }

    @Test
    void postsOneToThreeBuyOneLotAndFourIsACommodity() {
        CallPilotDryRun.Result r = CallPilotDryRun.run(posts(CallPilotDryRun.EXAMPLES.toArray(String[]::new)),
                contracts(), Settings.builder().build());
        List<CallPilotDryRun.Row> rows = r.rows();
        assertEquals(4, rows.size());
        assertEquals("BUY 1 lot (20)", rows.get(0).decision);
        assertEquals("160 ++", rows.get(0).entry);
        assertEquals("180 / 200", rows.get(0).targets);
        assertEquals("BUY 1 lot (20)", rows.get(1).decision);
        assertEquals("BUY 1 lot (20)", rows.get(2).decision);
        assertEquals("RISKY", rows.get(2).tag);
        assertEquals("170 - 180", rows.get(2).entry);
        assertEquals("REFUSED", rows.get(3).decision);
        assertTrue(rows.get(3).reason.contains("commodity"), rows.get(3).reason);
        assertTrue(rows.stream().allMatch(x -> x.claim().equals("no result posted")));
        String table = CallPilotDryRun.table(rows);
        assertTrue(table.startsWith("| Time | Tag | Contract | Entry | SL | Targets | Decision | Reason | Channel's claimed result |"));
        assertTrue(table.contains("| 28 Dec 10:00 | NORMAL | SENSEX 82700 PE 31 DEC 2026 | 160 ++ | 100 | 180 / 200 | BUY 1 lot (20) |"), table);
    }

    @Test
    void updatesAreLinkedAsTheChannelsClaimAndOldFormatsAreRefused() {
        List<ChannelPost> posts = new ArrayList<>(posts(CallPilotDryRun.EXAMPLES.get(0)));
        posts.add(new ChannelPost(6, -100, 105, 100L, "NEW", "Active", T.plusSeconds(10)));
        posts.add(new ChannelPost(7, -100, 106, 100L, "NEW", "165", T.plusSeconds(20)));
        posts.add(new ChannelPost(8, -100, 107, 100L, "NEW", "175", T.plusSeconds(30)));
        posts.add(new ChannelPost(2, -100, 101, 100L, "NEW", "160 to 200\nAll tg done", T.plusSeconds(60)));
        posts.add(new ChannelPost(3, -100, 102, null, "NEW", "SENSEX 83600 PUT BUY ABOVE ₹55-60", T.plusSeconds(120)));
        posts.add(new ChannelPost(4, -100, 103, null, "NEW", "Good morning", T.plusSeconds(180)));
        posts.add(new ChannelPost(5, -100, 104, null, "NEW", "Sl hit", T.plusSeconds(240)));
        CallPilotDryRun.Result r = CallPilotDryRun.run(posts, contracts(), Settings.builder().build());
        assertEquals(2, r.rows().size());
        assertEquals("active → 2 price posts, last 175 → 160 to 200, all targets done", r.rows().get(0).claim());
        assertEquals("REFUSED", r.rows().get(1).decision);
        assertEquals(1, r.ignored());
        assertEquals(1, r.unlinked().size()); // two calls that day, so "Sl hit" is not guessed
    }

    @Test
    void btstAndRiskOverTheLimitAreWatchOnly() {
        CallPilotDryRun.Result r = CallPilotDryRun.run(posts(CallPilotDryRun.EXAMPLES.get(1) + "\nBTST",
                "Sensex 82700 pe\nBuy 300\nTg 400\nSl 150"), contracts(), Settings.builder().build());
        assertEquals("WATCH ONLY", r.rows().get(0).decision);
        assertEquals("BTST", r.rows().get(0).tag);
        assertEquals("WATCH ONLY", r.rows().get(1).decision);
        assertTrue(r.rows().get(1).reason.contains("risks ₹3,000.00"), r.rows().get(1).reason);
    }
}
