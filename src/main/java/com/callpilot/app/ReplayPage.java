package com.callpilot.app;

import com.callpilot.core.Replay;
import com.callpilot.core.TradingEngine;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** REPLAY results, kept apart from the live results: every rule on the saved prices, 1 lot each. */
final class ReplayPage {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of("Asia/Kolkata"));

    private ReplayPage() {
    }

    static String render(LocalDate today, List<Replay.Line> table, List<Replay.CallReplay> calls) {
        StringBuilder b = new StringBuilder(8192).append(DashboardPage.HEAD);
        b.append("<header><h1>Replay</h1><p>REPLAY on saved live prices, not live results · <a href=\"/\">dashboard</a></p></header>")
                .append("<main><section><p>Every rule on every followed call, 1 lot each, using only the saved live prices after "
                        + "each post. UNKNOWN: the prices the rule needs were not saved (the tape started on 29 Dec 2026, and "
                        + "until 30 Dec only from each buy); those calls are not counted. Results are after charges.</p>")
                .append("<div class=scroll><table><tr><th>Rule<th class=n>").append(today).append(" (replay)<th>Calls bought / unknown")
                .append("<th class=n>All days (replay)<th>Calls bought / unknown / all</tr>");
        for (Replay.Line l : table) {
            b.append("<tr><td>").append(DashboardPage.esc(l.rule())).append("<td class=n>").append(money(l.today()))
                    .append("<td>").append(l.todayBought()).append(" / ").append(l.todayUnknown())
                    .append("<td class=n>").append(money(l.total())).append("<td>").append(l.totalBought()).append(" / ")
                    .append(l.totalUnknown()).append(" / ").append(l.calls()).append("</tr>");
        }
        b.append("</table></div></section>");
        for (Replay.CallReplay cr : calls) {
            b.append("<section><h2>").append(DashboardPage.esc(cr.call().name())).append(" · ").append(cr.call().tradeDate)
                    .append(cr.call().watchOnly ? " (watch only)" : "").append("</h2><p>Posted ")
                    .append(TIME.format(cr.call().postedAt != null ? cr.call().postedAt : cr.call().createdAt))
                    .append("</p><div class=scroll><table><tr><th>Rule<th>Replay<th class=n>Result<th>Detail</tr>");
            for (Replay.Outcome o : cr.outcomes()) {
                b.append("<tr><td>").append(DashboardPage.esc(o.rule())).append("<td>").append(o.kind())
                        .append("<td class=n>").append(o.net() == null ? "UNKNOWN" : money(o.net()))
                        .append("<td>").append(DashboardPage.esc(o.detail())).append("</tr>");
            }
            b.append("</table></div></section>");
        }
        return b.append("</main></body></html>").toString();
    }

    private static String money(BigDecimal v) {
        return (v.signum() > 0 ? "+" : "") + TradingEngine.rupees(v);
    }
}
