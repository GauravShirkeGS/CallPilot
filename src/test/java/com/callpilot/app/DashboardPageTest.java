package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ExitRule;
import com.callpilot.core.RuleReport;
import com.callpilot.core.Store;
import com.callpilot.core.Tag;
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

class DashboardPageTest {
    private static TradeCall call(String symbol, boolean watch) {
        TradeCall c = new TradeCall();
        c.id = UUID.randomUUID();
        c.tradeDate = LocalDate.of(2026, 12, 28);
        c.symbol = symbol;
        c.entry = new BigDecimal("150");
        c.stopLoss = new BigDecimal("146");
        c.target = new BigDecimal("158");
        c.targets = List.of(new BigDecimal("158"), new BigDecimal("165"));
        c.rule = ExitRule.T1;
        c.status = TradeCall.Status.WAITING;
        c.createdAt = Instant.parse("2026-12-28T05:00:00Z");
        c.watchOnly = watch;
        c.watchReason = watch ? "Stock calls are not traded: the account trades option lots only." : null;
        return c;
    }

    @Test
    void myAccountAndAllChannelCallsAreShownApartWithEveryPost() {
        List<Store.RuleResult> results = List.of(new Store.RuleResult(ExitRule.T1, new BigDecimal("400"), false, Tag.NORMAL, null),
                new Store.RuleResult(ExitRule.T1, new BigDecimal("-100"), true, Tag.BTST, null));
        Map<Tag, RuleReport.Stats> byTag = new LinkedHashMap<>();
        byTag.put(Tag.NORMAL, RuleReport.stats(ExitRule.T1, results.subList(0, 1)));
        byTag.put(Tag.RISKY, RuleReport.stats(ExitRule.T1, List.of()));
        TradingEngine.Account account = new TradingEngine.Account("SMALL", new BigDecimal("15000"), new BigDecimal("15400"),
                new BigDecimal("15000"), new BigDecimal("400"), new BigDecimal("10500"), false, true);
        TradingEngine.Snapshot s = new TradingEngine.Snapshot(false, true, BigDecimal.ZERO, new BigDecimal("2100"), 1, 3,
                List.of(call("INFY", false), call("TATA<b>", true)), account,
                RuleReport.of(results, r -> !r.watchOnly()), byTag, RuleReport.of(results, r -> true));
        List<JdbcStore.PostRow> posts = List.of(
                new JdbcStore.PostRow(Instant.parse("2026-12-28T05:00:00Z"), "Sensex 82700 pe\nBuy - 160 ++", "CALL", "NORMAL",
                        "SENSEX 82700 PE, nearest expiry", "ACCEPTED", "Accepted. Waiting", null, false),
                new JdbcStore.PostRow(Instant.parse("2026-12-28T05:05:00Z"), "Sl hit", "UPDATE", null, null, "SAVED AS CLAIM",
                        "update", "SL hit", false));
        String html = DashboardPage.render(s, posts, List.of(), Instant.parse("2026-12-28T05:10:00Z"));
        int mine = html.indexOf("My account: SMALL");
        int all = html.indexOf("All channel calls");
        int postsAt = html.indexOf("Channel posts");
        assertTrue(mine > 0 && all > mine && postsAt > all, "sections in order");
        assertTrue(html.contains("<dt>Set aside</dt><dd>₹400.00"));
        assertTrue(html.contains("Win rate") && html.contains("Average win") && html.contains("Average loss")
                && html.contains("Biggest fall"));
        assertTrue(html.contains("NORMAL and RISKY apart"));
        assertTrue(html.contains("SENSEX 82700 PE, nearest expiry") && html.contains("ACCEPTED"));
        assertTrue(html.contains("Claimed: SL hit <small>(not linked to a call)</small>"));
        assertTrue(html.contains("TATA&lt;b&gt;"));
        assertFalse(html.contains("TATA<b>"));
        // INFY is in My account's table, TATA in the watch-only table.
        assertTrue(html.indexOf("INFY") > mine && html.indexOf("INFY") < all);
        assertTrue(html.indexOf("TATA&lt;b&gt;") > all);
    }
}
