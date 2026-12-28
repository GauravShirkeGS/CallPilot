package com.callpilot.app;

import static com.callpilot.core.TradingEngine.rupees;

import com.callpilot.core.Position;
import com.callpilot.core.RuleReport;
import com.callpilot.core.Tag;
import com.callpilot.core.TradeCall;
import com.callpilot.core.TradingEngine.Account;
import com.callpilot.core.TradingEngine.Snapshot;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the read-only dashboard: "My account" (the SMALL account's trades and results) apart from "All channel
 * calls" (every call followed, watch-only ones included, 1 lot each), then every channel post with what was
 * understood, the decision and the reason. All text from messages goes through esc().
 */
public final class DashboardPage {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(IST);
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH).withZone(IST);

    private DashboardPage() {
    }

    public static String render(Snapshot s, List<JdbcStore.PostRow> posts, List<JdbcStore.LoggedMessage> messages,
                                Instant now) {
        return render(s, posts, messages, now, List.of(), null, Map.of());
    }

    /** health: one line per health check, then information lines such as the last post time. */
    public static String render(Snapshot s, List<JdbcStore.PostRow> posts, List<JdbcStore.LoggedMessage> messages,
                                Instant now, List<String> health, com.callpilot.core.TwoLots.Report twoLots,
                                Map<java.util.UUID, com.callpilot.core.DailySummary.ClaimRange> claims) {
        StringBuilder b = new StringBuilder(16384).append(HEAD);
        Account a = s.account();
        b.append("<header><h1>CallPilot</h1><p>Paper trading").append(s.simulatedPrices() ? " with simulated prices" : " with live Angel One prices")
                .append(" · updated ").append(TIME.format(now)).append("</p></header><main>");
        if (!health.isEmpty()) {
            b.append("<section><h2>Health</h2><ul>");
            for (String line : health) {
                b.append(line.contains("PROBLEM") ? "<li class=stop>" : "<li>").append(esc(line)).append("</li>");
            }
            b.append("</ul></section>");
        }
        if (s.stopped()) {
            b.append("<p class=stop>New trades are blocked by STOP ALL. Send RESUME on Telegram to allow them.</p>");
        }
        if (a.paused()) {
            b.append("<p class=stop>The account total fell to the floor of ").append(rupees(a.floor()))
                    .append(". No new trades until you send RESUME. Calls are still followed as watch only.</p>");
        }

        // ---- My account
        b.append("<section><h2>My account: ").append(esc(a.name())).append("</h2>")
                .append("<dl><div><dt>Total</dt><dd>").append(rupees(a.total()))
                .append("</dd></div><div><dt>Purse</dt><dd>").append(rupees(a.purse()))
                .append("</dd></div><div><dt>Set aside</dt><dd>").append(rupees(a.setAside()))
                .append("</dd></div><div><dt>Today after charges</dt><dd>").append(money(s.realisedToday()))
                .append("</dd></div><div><dt>Trades today</dt><dd>").append(s.tradesToday()).append(s.maxTrades() > 0 ? " of " + s.maxTrades() : "")
                .append("</dd></div><div><dt>Risk left today</dt><dd>").append(rupees(s.riskLeft())).append("</dd></div></dl>")
                .append("<p>Capital ").append(rupees(a.capital())).append(" · new trades stop at a total of ").append(rupees(a.floor()))
                .append(" · total = capital + realised results after charges; purse = the lower of capital and total.</p>");
        List<TradeCall> mine = s.calls().stream().filter(c -> !c.watchOnly).toList();
        b.append("<h3>Trades</h3>");
        callTable(b, mine, false, "No account trades today.", claims);
        b.append("<h3>Exit rules on my account</h3>");
        ruleTable(b, s.accountRules());
        b.append("<h3>NORMAL and RISKY apart (main rule)</h3><div class=scroll><table><tr><th>Tag")
                .append(STATS_HEAD);
        for (Map.Entry<Tag, RuleReport.Stats> e : s.accountByTag().entrySet()) {
            statsRow(b, e.getKey().name(), e.getValue());
        }
        b.append("</table></div>");
        if (twoLots != null) {
            twoLots(b, twoLots);
        }
        b.append("</section>");

        // ---- All channel calls
        List<TradeCall> watched = s.calls().stream().filter(c -> c.watchOnly).toList();
        b.append("<section><h2>All channel calls</h2><p>Every call that was followed: the account's trades and the "
                + "watch-only calls (BTST, stocks, and calls skipped by a limit). Watch-only calls are 1 lot on live prices, "
                + "never the account's money and never part of its result.</p><h3>Watch only</h3>");
        callTable(b, watched, true, "No watch-only calls today.", claims);
        b.append("<h3>Exit rules on all calls</h3>");
        ruleTable(b, s.channelRules());
        b.append("</section>");

        // ---- Every post
        b.append("<section><h2>Channel posts</h2><p>What was understood, the decision and the reason, for every post. "
                + "Updates are never traded: they are saved as the channel's claimed result.</p>");
        if (posts.isEmpty()) {
            b.append("<p class=empty>No channel posts yet.</p>");
        } else {
            b.append("<div class=scroll><table><tr><th>Posted<th>Post<th>Understood<th>Decision<th>Reason / claimed result</tr>");
            for (JdbcStore.PostRow p : posts) {
                b.append("<tr><td>").append(p.postedAt() == null ? "–" : DAY_TIME.format(p.postedAt()))
                        .append("<td class=pre>").append(esc(p.text()))
                        .append("<td>").append(p.understood() == null ? "–" : esc(p.understood()))
                        .append(p.tag() != null && !p.tag().equals("NORMAL") ? " <b>" + esc(p.tag()) + "</b>" : "")
                        .append("<td>").append(esc(p.decision()))
                        .append("<td class=pre>").append(p.claim() != null
                                ? "Claimed: " + esc(p.claim()) + (p.linked() ? "" : " <small>(not linked to a call)</small>")
                                : esc(p.reason())).append("</tr>");
            }
            b.append("</table></div>");
        }
        b.append("</section>");

        b.append("<section><h2>Latest bot messages</h2>");
        if (messages.isEmpty()) {
            b.append("<p class=empty>No messages yet.</p>");
        } else {
            b.append("<div class=scroll><table><tr><th>Received<th>Message<th>Reply<th class=n>App took</tr>");
            for (JdbcStore.LoggedMessage m : messages) {
                b.append("<tr><td>").append(TIME.format(m.receivedAt())).append("<td class=pre>").append(esc(m.body()))
                        .append("<td class=pre>").append(m.reply() == null ? "–" : esc(m.reply())).append("<td class=n>")
                        .append(m.processingMs() == null ? "–" : String.format(Locale.ENGLISH, "%.0f ms", Math.ceil(m.processingMs()))).append("</tr>");
            }
            b.append("</table></div>");
        }
        return b.append("</section></main></body></html>").toString();
    }

    private static final String STATS_HEAD = "<th class=n>Trades<th class=n>Net result<th class=n>Win rate"
            + "<th class=n>Average win<th class=n>Average loss<th class=n>Biggest fall</tr>";

    /** The account's finished trades again with 2 lots. Display only. */
    private static void twoLots(StringBuilder b, com.callpilot.core.TwoLots.Report r) {
        b.append("<h3>2 lots instead of 1 (display only)</h3><p>The account's finished trades with 2 lots, after the "
                + "charges for 2 lots. The account still trades 1 lot; nothing here changes a decision.</p>");
        if (r.calls().isEmpty()) {
            b.append("<p class=empty>No finished account trades yet.</p>");
            return;
        }
        b.append("<div class=scroll><table><tr><th>Exit rule<th>All calls: trades<th>Net<th>Biggest fall"
                + "<th>Within the risk limit: trades<th>Net<th>Biggest fall</tr>");
        for (int i = 0; i < r.allCalls().size(); i++) {
            RuleReport.Stats all = r.allCalls().get(i);
            RuleReport.Stats within = r.withinRisk().get(i);
            b.append("<tr><td>").append(all.rule().name())
                    .append("<td class=n>").append(all.trades()).append("<td class=n>").append(money(all.net()))
                    .append("<td class=n>").append(fall(all.biggestFall()))
                    .append("<td class=n>").append(within.trades()).append("<td class=n>").append(money(within.net()))
                    .append("<td class=n>").append(fall(within.biggestFall())).append("</tr>");
        }
        b.append("</table></div><div class=scroll><table><tr><th>Call<th>2 lots cost<th>2 lots risk<th>With 2 lots ("
                + "main rule)<th>Note</tr>");
        for (com.callpilot.core.TwoLots.CallRow row : r.calls()) {
            List<String> notes = new java.util.ArrayList<>();
            if (!row.withinRisk()) {
                notes.add("over the risk limit");
            }
            if (!row.affordable()) {
                notes.add("the account could not afford it");
            }
            java.math.BigDecimal main = row.netByRule().get(row.call().rule);
            b.append(notes.isEmpty() ? "<tr><td>" : "<tr class=stop><td>").append(esc(row.call().name()))
                    .append(" <small>").append(row.call().tradeDate).append("</small>")
                    .append("<td class=n>").append(rupees(row.cost())).append("<td class=n>").append(rupees(row.risk()))
                    .append("<td class=n>").append(main == null ? "–" : money(main))
                    .append("<td>").append(notes.isEmpty() ? "passes" : String.join(", ", notes)).append("</tr>");
        }
        b.append("</table></div>");
    }

    private static String fall(java.math.BigDecimal f) {
        return f.signum() == 0 ? rupees(f) : money(f.negate());
    }

    private static void ruleTable(StringBuilder b, List<RuleReport.Stats> rules) {
        int finished = rules.isEmpty() ? 0 : rules.get(0).trades();
        b.append("<p>").append(finished).append(finished == 1 ? " finished call" : " finished calls")
                .append(", after charges.").append(finished < 100 ? " Too few to be sure: treat differences as luck for now." : "")
                .append("</p><div class=scroll><table><tr><th>Exit rule").append(STATS_HEAD);
        for (RuleReport.Stats r : rules) {
            statsRow(b, r.rule().name() + " <small>" + esc(r.rule().label) + "</small>", r);
        }
        b.append("</table></div>");
    }

    private static void statsRow(StringBuilder b, String name, RuleReport.Stats r) {
        b.append("<tr><td>").append(name)
                .append("<td class=n>").append(r.trades())
                .append("<td class=n>").append(money(r.net()))
                .append("<td class=n>").append(r.trades() == 0 ? "–" : r.winRate().toPlainString() + "%")
                .append("<td class=n>").append(money(r.averageWin()))
                .append("<td class=n>").append(money(r.averageLoss()))
                .append("<td class=n>").append(r.biggestFall().signum() == 0 ? rupees(r.biggestFall()) : money(r.biggestFall().negate()))
                .append("</tr>");
    }

    private static void callTable(StringBuilder b, List<TradeCall> calls, boolean watch, String empty,
                                  Map<java.util.UUID, com.callpilot.core.DailySummary.ClaimRange> claims) {
        if (calls.isEmpty()) {
            b.append("<p class=empty>").append(empty).append("</p>");
            return;
        }
        b.append("<div class=scroll><table><tr><th>Stock / option<th>Status<th>").append(watch ? "Why not traded" : "Exit rule")
                .append("<th class=n>Quantity open<th class=n>Bought<th class=n>Last<th class=n>Stop loss<th class=n>Targets<th class=n>")
                .append(watch ? "Would have made" : "Booked").append("<th>Details</tr>");
        for (TradeCall c : calls) {
            Position m = c.main();
            b.append("<tr><td><b>").append(esc(c.name())).append("</b>")
                    .append(c.tag != Tag.NORMAL ? " <b>" + c.tag + "</b>" : "")
                    .append(c.isOption() ? "<br><small>" + esc(c.contract.exchange()) + " · lot " + c.lotSize() + "</small>" : "")
                    .append("<td>").append(status(c, m)).append("<td>").append(watch ? esc(c.watchReason) : esc(c.rule.label))
                    .append("<td class=n>").append(m == null ? "–" : m.openQuantity + " of " + m.quantity + (c.isOption() ? " (" + m.lots() + (m.lots() == 1 ? " lot)" : " lots)") : ""))
                    .append("<td class=n>").append(m == null ? "–" : rupees(m.buyPrice))
                    .append("<td class=n>").append(c.lastPrice == null ? "–" : rupees(c.lastPrice))
                    .append("<td class=n>").append(rupees(m == null ? c.stopLoss : m.stop))
                    .append("<td class=n>").append(targets(c))
                    .append("<td class=n>").append(m == null ? "–" : c.unreliable ? "not counted" : money(m.net()))
                    .append("<td><small>").append(details(c, m, claims.get(c.id))).append("</small></tr>");
        }
        b.append("</table></div>");
    }

    /** Times, sale, highest and lowest after the buy, and the channel's claimed range. Unknown values are left out. */
    private static String details(TradeCall c, Position m, com.callpilot.core.DailySummary.ClaimRange claim) {
        List<String> parts = new java.util.ArrayList<>();
        if (c.postedAt != null) {
            parts.add("posted " + TIME.format(c.postedAt));
        }
        if (c.boughtAt != null) {
            parts.add("bought " + TIME.format(c.boughtAt)
                    + (c.minutesToEntry != null ? " (" + c.minutesToEntry.stripTrailingZeros().toPlainString() + " min)" : ""));
        }
        if (m != null && !m.isOpen() && m.closedAt != null) {
            parts.add("sold " + TIME.format(m.closedAt) + " at " + rupees(com.callpilot.core.DailySummary.soldAt(m)));
        }
        if (c.highAfterBuy != null) {
            parts.add("high " + rupees(c.highAfterBuy) + ", low " + rupees(c.lowAfterBuy));
        }
        if (claim != null) {
            parts.add("channel claimed " + claim.from().stripTrailingZeros().toPlainString() + " to "
                    + claim.to().stripTrailingZeros().toPlainString());
        }
        return parts.isEmpty() ? "–" : esc(String.join(" · ", parts));
    }

    private static String targets(TradeCall c) {
        List<BigDecimal> t = c.targets == null || c.targets.isEmpty() ? List.of(c.target) : c.targets;
        return String.join(" / ", t.stream().map(v -> v.stripTrailingZeros().toPlainString()).toList());
    }

    private static String status(TradeCall c, Position m) {
        return switch (c.status) {
            case WAITING -> "Waiting for " + rupees(c.entry);
            case OPEN -> "Open";
            case CLOSED -> (c.unreliable ? "<b class=down>UNRELIABLE</b> (left out of results) " : "") + "Closed: " + esc(m.exitReason);
            case CANCELLED -> "Not bought: " + esc(c.note);
        };
    }

    private static String money(BigDecimal v) {
        String css = v.signum() > 0 ? "up" : v.signum() < 0 ? "down" : "";
        return "<span class=\"" + css + "\">" + (v.signum() > 0 ? "+" : "") + rupees(v) + "</span>";
    }

    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static final String HEAD = """
            <!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">
            <meta http-equiv="refresh" content="3"><title>CallPilot</title><style>
            :root{color-scheme:light dark;--bg:#f5f7f8;--card:#fff;--ink:#17242b;--soft:#56666f;--line:#dbe2e5;--up:#0b7a4b;--down:#b3261e}
            @media(prefers-color-scheme:dark){:root{--bg:#10181c;--card:#182328;--ink:#e6edf0;--soft:#9db0b9;--line:#2b3a41;--up:#5cd09b;--down:#ff8f85}}
            *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.5 system-ui,sans-serif}
            header,main{max-width:1100px;margin:auto;padding:0 20px}header{padding-top:28px}main{padding-bottom:48px}
            h1{font-size:26px;margin:0}h2{font-size:18px;margin:34px 0 8px}p{margin:4px 0 12px;color:var(--soft)}
            dl{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:12px;margin:22px 0 0}
            dl div,.scroll,.empty,.stop{background:var(--card);border:1px solid var(--line);border-radius:8px}
            dl div,.empty,.stop{padding:14px 16px}dt{color:var(--soft)}dd{margin:2px 0 0;font-size:24px;font-weight:600}
            .stop{border-color:var(--down);color:var(--down);margin-top:18px}.scroll{overflow-x:auto}
            table{border-collapse:collapse;width:100%}th,td{text-align:left;padding:10px 14px;vertical-align:top}
            th{color:var(--soft);font-weight:500;white-space:nowrap}tr+tr td{border-top:1px solid var(--line)}
            .n{text-align:right;font-variant-numeric:tabular-nums;white-space:nowrap}.pre{white-space:pre-line}
            .up{color:var(--up)}.down{color:var(--down)}section{margin-top:34px}section>h2{margin-top:0;font-size:22px}small,.soft{color:var(--soft)}</style></head><body>
            """;
}
