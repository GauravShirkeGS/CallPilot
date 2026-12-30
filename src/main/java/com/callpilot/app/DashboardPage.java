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
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH).withZone(IST);

    private DashboardPage() {
    }

    public static String render(Snapshot s, List<JdbcStore.PostRow> posts, List<JdbcStore.LoggedMessage> messages,
                                Instant now) {
        return render(s, posts, messages, now, List.of(), null, Map.of());
    }

    /** health: one line per health check, then information lines such as the last post time. */
    public static String render(Snapshot s, List<JdbcStore.PostRow> posts, List<JdbcStore.LoggedMessage> messages,
                                Instant now, List<String> health, com.callpilot.core.LotComparison.Report lots,
                                Map<java.util.UUID, com.callpilot.core.DailySummary.ClaimRange> claims) {
        return render(s, posts, messages, now, health, lots, claims, null);
    }

    /**
     * The account's results before and after the rules change of rulesFrom: one (trade date, result after charges)
     * per closed account trade, UNRELIABLE ones left out.
     */
    public record Periods(java.time.LocalDate rulesFrom, List<Map.Entry<java.time.LocalDate, java.math.BigDecimal>> results,
                          com.callpilot.core.RealMoneyLine.Result realMoney) {}

    public static String render(Snapshot s, List<JdbcStore.PostRow> posts, List<JdbcStore.LoggedMessage> messages,
                                Instant now, List<String> health, com.callpilot.core.LotComparison.Report lots,
                                Map<java.util.UUID, com.callpilot.core.DailySummary.ClaimRange> claims, Periods periods) {
        return render(s, posts, messages, now, health, lots, claims, periods, null);
    }

    /** Calls the channel deleted, and older channel history (before 28 Dec 2026, may be incomplete). */
    public record Extra(com.callpilot.core.DeletedCalls.Summary deleted, Map<java.time.LocalDate, Integer> olderCalls,
                        java.time.LocalDate safeLockFrom, List<Map.Entry<java.time.LocalDate, java.math.BigDecimal>> results) {
        public Extra(com.callpilot.core.DeletedCalls.Summary deleted, Map<java.time.LocalDate, Integer> olderCalls) {
            this(deleted, olderCalls, null, List.of());
        }
    }

    public static String render(Snapshot s, List<JdbcStore.PostRow> posts, List<JdbcStore.LoggedMessage> messages,
                                Instant now, List<String> health, com.callpilot.core.LotComparison.Report lots,
                                Map<java.util.UUID, com.callpilot.core.DailySummary.ClaimRange> claims, Periods periods,
                                Extra extra) {
        StringBuilder b = new StringBuilder(16384).append(HEAD);
        Account a = s.account();
        b.append("<header><h1>CallPilot</h1><p>Paper trading").append(s.simulatedPrices() ? " with simulated prices" : " with live Angel One prices")
                .append(" · updated ").append(TIME.format(now)).append(" · <a href=\"/check\">Channel price check</a> · <a href=\"/replay\">Replay</a></p></header><main>");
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
                .append("</dd></div><div><dt>Risk left today</dt><dd>").append(s.riskLeft() == null ? "no daily limit" : rupees(s.riskLeft())).append("</dd></div></dl>")
                .append("<p>Capital ").append(rupees(a.capital())).append(a.floorStops() ? " · new trades stop at a total of " : " · warning at a total of ").append(rupees(a.floor()))
                .append(" · total = capital + realised results after charges; purse = the lower of capital and total.</p>");
        if (periods != null && periods.rulesFrom() != null) {
            periods(b, periods);
        }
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
        b.append("</table></div></section>");

        // ---- All channel calls
        List<TradeCall> watched = s.calls().stream().filter(c -> c.watchOnly).toList();
        b.append("<section><h2>All channel calls</h2><p>Every call that was followed: the account's trades and the "
                + "watch-only calls (BTST, stocks, and calls skipped by a limit). Watch-only calls are 1 lot on live prices, "
                + "never the account's money and never part of its result.</p><h3>Watch only</h3>");
        callTable(b, watched, true, "No watch-only calls today.", claims);
        b.append("<h3>Exit rules on all calls</h3><p>The channel's score: only calls recorded live since 28 Dec 2026; a"
                + " second try at the same option counts once.</p>");
        ruleTable(b, s.channelRules());
        b.append("</section>");
        if (lots != null) {
            lots(b, lots);
        }
        if (periods != null && periods.realMoney() != null) {
            realMoney(b, periods.rulesFrom(), periods.realMoney());
        }
        if (extra != null) {
            extra(b, extra);
        }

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

    /** Lot sizes compared: the account's trades, then all channel calls. Display only. */
    private static void extra(StringBuilder b, Extra x) {
        b.append("<section><h2>Account exit rule</h2>");
        if (x.safeLockFrom() == null) {
            b.append("<p>T1 (sell all at target 1). SAFE_LOCK runs in the background on every call; the account switches to it"
                    + " only after the replay is approved.</p>");
        } else {
            String day = DAY.format(x.safeLockFrom());
            b.append("<p>T1 before ").append(day).append(", SAFE_LOCK from ").append(day)
                    .append(" (T1 runs in the background).</p><div class=scroll><table><tr><th>Period<th>Trades<th>Won<th>Result after charges</tr>");
            for (boolean after : new boolean[] {false, true}) {
                List<java.math.BigDecimal> nets = x.results().stream()
                        .filter(e -> !e.getKey().isBefore(x.safeLockFrom()) == after).map(Map.Entry::getValue).toList();
                long won = nets.stream().filter(n -> n.signum() > 0).count();
                java.math.BigDecimal sum = nets.stream().reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
                b.append("<tr><td>").append(after ? "From " + day + ": SAFE_LOCK" : "Before " + day + ": T1").append("<td>")
                        .append(nets.size()).append("<td>").append(won).append("<td>").append(money(sum)).append("</tr>");
            }
            b.append("</table></div>");
        }
        b.append("</section>");
        com.callpilot.core.DeletedCalls.Summary d = x.deleted();
        if (d != null) {
            b.append("<section><h2>Calls deleted by the channel</h2><p>Never removed from our records. Winning: ")
                    .append(d.winning()).append(" · losing: ").append(d.losing()).append(" · deleted before our result: ")
                    .append(d.beforeResult()).append(" · never bought: ").append(d.neverBought()).append("</p>");
            if (d.rows().isEmpty()) {
                b.append("<p>No call deleted.</p>");
            } else {
                b.append("<table><tr><th>Posted</th><th>Call</th><th>Our result</th><th>Result at</th><th>Deleted at</th>"
                        + "<th>Minutes after the result</th></tr>");
                for (com.callpilot.core.DeletedCalls.Row r : d.rows()) {
                    TradeCall c = r.call();
                    b.append("<tr><td>").append(c.postedAt == null ? "" : esc(DAY_TIME.format(c.postedAt)))
                            .append("</td><td>").append(esc(c.contract != null ? c.contract.fullName() : c.symbol))
                            .append(c.watchOnly ? " (watch only)" : "").append("</td><td>")
                            .append(r.result() == null ? "no result" : rupees(r.result())).append("</td><td>")
                            .append(r.resultAt() == null ? "" : esc(DAY_TIME.format(r.resultAt()))).append("</td><td>")
                            .append(esc(DAY_TIME.format(r.deletedAt()))).append("</td><td>")
                            .append(r.minutesAfter() != null ? r.minutesAfter().toString()
                                    : c.positions.isEmpty() ? "never bought" : "deleted before the result")
                            .append("</td></tr>");
                }
                b.append("</table>");
            }
            b.append("</section>");
        }
        if (x.olderCalls() != null) {
            int total = x.olderCalls().values().stream().mapToInt(Integer::intValue).sum();
            b.append("<section><h2>Older channel history <small>may be incomplete</small></h2><p>Before 28 Dec 2026"
                    + " posts were not all recorded live, so these calls are not in the channel's score: ").append(total)
                    .append(" calls read from saved posts");
            if (!x.olderCalls().isEmpty()) {
                b.append(" (");
                b.append(String.join(", ", x.olderCalls().entrySet().stream()
                        .map(e -> e.getKey().getDayOfMonth() + " " + e.getKey().getMonth().toString().substring(0, 1)
                                + e.getKey().getMonth().toString().substring(1, 3).toLowerCase() + ": " + e.getValue()).toList()));
                b.append(")");
            }
            b.append(". See the dry run for each one.</p></section>");
        }
    }

    private static void periods(StringBuilder b, Periods p) {
        String day = DAY.format(p.rulesFrom());
        b.append("<h3>Before and after the rules change of ").append(day).append("</h3>")
                .append("<div class=scroll><table><tr><th>Period<th>Trades<th>Won<th>Result after charges</tr>");
        for (boolean after : new boolean[] {false, true}) {
            List<java.math.BigDecimal> nets = p.results().stream()
                    .filter(e -> !e.getKey().isBefore(p.rulesFrom()) == after).map(Map.Entry::getValue).toList();
            long won = nets.stream().filter(n -> n.signum() > 0).count();
            java.math.BigDecimal sum = nets.stream().reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
            b.append("<tr><td>").append(after ? "From " + day + ": risk ₹3,000 a trade, most lots that fit, no daily limits"
                    : "Before " + day + ": 1 lot, risk ₹2,100, 3 a day")
                    .append("<td>").append(nets.size()).append("<td>").append(won).append("<td>").append(money(sum)).append("</tr>");
        }
        b.append("</table></div>");
    }

    private static void realMoney(StringBuilder b, java.time.LocalDate from, com.callpilot.core.RealMoneyLine.Result r) {
        b.append("<section><h2>Real money rules (display only)</h2><p>The same calls from ").append(DAY.format(from))
                .append(", from ₹15,000: 1 lot, at most ₹2,100 risk a trade, at most ₹2,100 loss a day, at most 3 trades a "
                        + "day, 1 open trade, and a stop for good at ₹10,500. Each trade sells at the T1 test's prices. "
                        + "No alerts are sent for this line.</p>")
                .append("<dl><div><dt>Total</dt><dd>").append(money(r.total()))
                .append("</dd></div><div><dt>Balance</dt><dd>").append(rupees(r.balance()))
                .append("</dd></div><div><dt>Biggest fall</dt><dd>").append(rupees(r.biggestFall()))
                .append("</dd></div><div><dt>Trades</dt><dd>").append(r.trades())
                .append("</dd></div><div><dt>Would have stopped</dt><dd>")
                .append(r.stoppedOn() == null ? "not stopped" : DAY.format(r.stoppedOn())).append("</dd></div></dl>");
        if (r.unreliableLeftOut() > 0) {
            b.append("<p>").append(r.unreliableLeftOut()).append(" UNRELIABLE trade(s) left out.</p>");
        }
        if (r.rows().isEmpty()) {
            b.append("<p>No finished calls since the rules change yet.</p>");
        } else {
            b.append("<div class=scroll><table><tr><th>Call<th>Taken<th>Result after charges / why not</tr>");
            for (com.callpilot.core.RealMoneyLine.Row row : r.rows()) {
                b.append("<tr><td>").append(esc(row.call().name())).append(" (").append(row.call().tradeDate).append(")<td>")
                        .append(row.taken() ? "yes" : "no").append("<td>")
                        .append(row.taken() ? money(row.net()) : esc(row.why())).append("</tr>");
            }
            b.append("</table></div>");
        }
        b.append("</section>");
    }

    private static void lots(StringBuilder b, com.callpilot.core.LotComparison.Report r) {
        b.append("<section><h2>Lot sizes compared (display only)</h2><p>Each column starts at ₹15,000 and keeps its own "
                + "balance, updated after every trade. All columns sell at the T1 prices; only the number of lots changes, "
                + "and the charges are worked out for that size. Purse = the lower of ₹15,000 and the balance, minus "
                + "money in the column's open trades. UNRELIABLE trades are left out. Column (c) keeps the ₹2,100 risk "
                + "limit.</p>");
        b.append("<h3>My account's trades</h3>");
        if (r.matches()) {
            b.append("<p>Check: column (a) matches the account's real result on option trades")
                    .append(r.rulesFrom() == null ? "" : " before " + DAY.format(r.rulesFrom()) + " (when it traded 1 lot)")
                    .append(" (").append(money(r.realAccountResult())).append(").</p>");
        } else {
            b.append("<p class=stop>WARNING: column (a) (").append(money(r.account().stats(com.callpilot.core.LotComparison.Column.ONE).total()))
                    .append(") does not match the account's real result on option trades (").append(money(r.realAccountResult()))
                    .append("). Treat this table with care.</p>");
        }
        lotTable(b, r.account());
        b.append("<h3>All channel calls <small>not possible with the account's 1-trade and 3-a-day limits</small></h3>");
        lotTable(b, r.all());
        b.append("<p>The daily loss limit is not applied in these columns.</p></section>");
    }

    private static void lotTable(StringBuilder b, com.callpilot.core.LotComparison.Table t) {
        if (t.unreliableLeftOut() > 0) {
            b.append("<p>").append(t.unreliableLeftOut()).append(t.unreliableLeftOut() == 1 ? " UNRELIABLE trade" : " UNRELIABLE trades")
                    .append(" left out.</p>");
        }
        if (t.rows().isEmpty()) {
            b.append("<p class=empty>No finished option trades yet.</p>");
            return;
        }
        if (t.tooFew()) {
            b.append("<p class=stop>Too few trades to decide (").append(t.rows().size()).append(" of at least ")
                    .append(com.callpilot.core.LotComparison.TOO_FEW).append(").</p>");
        }
        b.append("<div class=scroll><table><tr><th>Column<th class=n>Trades<th class=n>Skipped<th class=n>Total"
                + "<th class=n>Biggest single loss<th class=n>Biggest fall<th class=n>Lowest balance<th class=n>Balance</tr>");
        for (com.callpilot.core.LotComparison.Stats s : t.stats()) {
            b.append("<tr><td>").append(esc(s.column().label)).append("<td class=n>").append(s.trades())
                    .append("<td class=n>").append(s.skipped()).append("<td class=n>").append(money(s.total()))
                    .append("<td class=n>").append(s.biggestLoss().signum() == 0 ? rupees(s.biggestLoss()) : money(s.biggestLoss()))
                    .append("<td class=n>").append(fall(s.biggestFall()))
                    .append("<td class=n>").append(rupees(s.lowestBalance()))
                    .append("<td class=n>").append(rupees(s.balance())).append("</tr>");
        }
        b.append("</table></div><div class=scroll><table><tr><th>Call<th class=n>Bought<th class=n>Sold");
        for (com.callpilot.core.LotComparison.Column c : com.callpilot.core.LotComparison.Column.values()) {
            b.append("<th>").append(esc(c.label));
        }
        b.append("</tr>");
        for (com.callpilot.core.LotComparison.Row row : t.rows()) {
            b.append("<tr><td>").append(esc(row.call().name())).append(row.call().watchOnly ? " <small>watch only</small>" : "")
                    .append(" <small>").append(row.call().tradeDate).append("</small>")
                    .append("<td class=n>").append(rupees(row.buy())).append("<td class=n>").append(rupees(row.sold()));
            for (com.callpilot.core.LotComparison.Column c : com.callpilot.core.LotComparison.Column.values()) {
                com.callpilot.core.LotComparison.Cell cell = row.cells().get(c);
                b.append("<td>").append(cell.lots() == 0 ? "<small>skipped: " + esc(cell.skipped()) + "</small>"
                        : cell.lots() + (cell.lots() == 1 ? " lot: " : " lots: ") + money(cell.net()));
            }
            b.append("</tr>");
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
        if (c.slUpdateTo != null) {
            parts.add("SL UPDATE to " + rupees(c.slUpdateTo) + " at " + TIME.format(c.slUpdateAt) + " (not followed)");
        }
        if (c.activeAt != null) {
            parts.add("ACTIVE at " + TIME.format(c.activeAt));
        }
        if (c.notActiveAt != null) {
            Position t1 = c.positions.stream().filter(p -> !p.main && p.rule == com.callpilot.core.ExitRule.T1).findFirst().orElse(null);
            parts.add("NOT ACTIVE at " + TIME.format(c.notActiveAt) + (t1 == null ? ""
                    : t1.isOpen() ? "; without this exit: T1 test still running"
                    : "; without this exit (T1 test): " + (t1.net().signum() > 0 ? "+" : "") + rupees(t1.net())));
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

    static final String HEAD = """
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
