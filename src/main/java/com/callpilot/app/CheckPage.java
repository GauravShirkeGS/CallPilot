package com.callpilot.app;

import com.callpilot.core.ClaimCheck;
import com.callpilot.core.PostPrices;
import com.callpilot.core.TradingEngine;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The channel price check: for each call, was the entry price available after the post, and were the claims possible. */
final class CheckPage {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of("Asia/Kolkata"));

    private CheckPage() {
    }

    static String render(LocalDate day, List<ClaimCheck.Result> results, Map<UUID, List<PostPrices.Check>> postPrices) {
        StringBuilder b = new StringBuilder(8192).append(DashboardPage.HEAD);
        b.append("<header><h1>Channel price check</h1><p>").append(day).append(" · <a href=\"/check?day=").append(day.minusDays(1))
                .append("\">previous day</a> · <a href=\"/\">dashboard</a></p></header><main><section><p>Only our own saved "
                        + "live prices after each post are used. UNKNOWN means the prices needed were not saved (the price "
                        + "tape started on 29 Dec 2026, and until 30 Dec only from each buy); it is never an estimate.</p></section>");
        if (results.isEmpty()) {
            b.append("<section><p>No calls that day.</p></section>");
        }
        for (ClaimCheck.Result r : results) {
            b.append("<section><h2>").append(DashboardPage.esc(r.call().name())).append(r.call().watchOnly ? " (watch only)" : "")
                    .append("</h2><p>Posted ").append(TIME.format(r.postedAt())).append(" · entry ")
                    .append(TradingEngine.rupees(r.entryLow())).append(" to ").append(TradingEngine.rupees(r.entryHigh()))
                    .append(" · prices saved ").append(r.tapeFrom() == null ? "none after the post" : "from " + TIME.format(r.tapeFrom()))
                    .append(r.covered() ? "" : " (do not cover the post)").append("</p>")
                    .append("<p>Entry price available after the post: <b>").append(r.entryAvailable()).append("</b> · ")
                    .append(DashboardPage.esc(r.entryDetail())).append("</p>");
            List<PostPrices.Check> checks = postPrices.getOrDefault(r.call().id, List.of());
            if (!checks.isEmpty()) {
                b.append("<h3>Our price at each post</h3><div class=scroll><table><tr><th>Post<th>Time<th>Our price<th>1 minute later</tr>");
                for (PostPrices.Check c : checks) {
                    b.append("<tr><td>").append(DashboardPage.esc(c.post())).append("<td>").append(TIME.format(c.postedAt()))
                            .append("<td>").append(price(c.atPost())).append("<td>").append(price(c.later())).append("</tr>");
                }
                b.append("</table></div>");
            }
            if (!r.claims().isEmpty()) {
                b.append("<h3>The channel's claims</h3><div class=scroll><table><tr><th>Time<th>Said<th>Possible?<th>Detail</tr>");
                for (ClaimCheck.Line l : r.claims()) {
                    b.append("<tr><td>").append(TIME.format(l.post().at())).append("<td>").append(DashboardPage.esc(l.post().said()))
                            .append("<td>").append(l.verdict()).append("<td>").append(DashboardPage.esc(l.detail())).append("</tr>");
                }
                b.append("</table></div>");
            }
            b.append("</section>");
        }
        return b.append("</main></body></html>").toString();
    }

    private static String price(BigDecimal p) {
        return p == null ? "UNKNOWN" : TradingEngine.rupees(p);
    }
}
