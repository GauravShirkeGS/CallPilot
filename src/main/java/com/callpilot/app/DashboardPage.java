package com.callpilot.app;

import static com.callpilot.core.TradingEngine.rupees;

import com.callpilot.core.ExitRule;
import com.callpilot.core.Position;
import com.callpilot.core.TradeCall;
import com.callpilot.core.TradingEngine.RuleStats;
import com.callpilot.core.TradingEngine.Snapshot;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Builds the read-only dashboard. All text from messages goes through esc(). */
public final class DashboardPage {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of("Asia/Kolkata"));

    private DashboardPage() {
    }

    public static String render(Snapshot s, List<JdbcStore.LoggedMessage> messages, Instant now) {
        StringBuilder b = new StringBuilder(8192).append(HEAD);
        b.append("<header><h1>CallPilot</h1><p>Paper trading").append(s.simulatedPrices() ? " with simulated prices" : " with live Angel One prices")
                .append(" · updated ").append(TIME.format(now)).append("</p></header><main>");
        if (s.stopped()) {
            b.append("<p class=stop>New trades are blocked. Send RESUME on Telegram to allow them.</p>");
        }
        b.append("<dl><div><dt>Today after charges</dt><dd>").append(money(s.realisedToday()))
                .append("</dd></div><div><dt>Trades today</dt><dd>").append(s.tradesToday()).append(s.maxTrades() > 0 ? " of " + s.maxTrades() : "")
                .append("</dd></div><div><dt>Risk left today</dt><dd>").append(rupees(s.riskLeft())).append("</dd></div></dl>");

        b.append("<h2>Calls</h2>");
        if (s.calls().isEmpty()) {
            b.append("<p class=empty>No calls today. Send a BUY message to the Telegram bot.</p>");
        } else {
            b.append("<div class=scroll><table><tr><th>Stock / option<th>Status<th>Exit rule<th class=n>Quantity open<th class=n>Bought<th class=n>Last<th class=n>Stop loss<th class=n>Target<th class=n>Booked</tr>");
            for (TradeCall c : s.calls()) {
                Position m = c.main();
                b.append("<tr><td><b>").append(esc(c.name())).append("</b>")
                        .append(c.isOption() ? "<br><small>" + esc(c.contract.exchange()) + " · lot " + c.lotSize() + "</small>" : "")
                        .append("<td>").append(status(c, m)).append("<td>").append(c.rule.label)
                        .append("<td class=n>").append(m == null ? "–" : m.openQuantity + " of " + m.quantity + (c.isOption() ? " (" + m.lots() + (m.lots() == 1 ? " lot)" : " lots)") : ""))
                        .append("<td class=n>").append(m == null ? "–" : rupees(m.buyPrice))
                        .append("<td class=n>").append(c.lastPrice == null ? "–" : rupees(c.lastPrice))
                        .append("<td class=n>").append(rupees(m == null ? c.stopLoss : m.stop))
                        .append("<td class=n>").append(rupees(c.target))
                        .append("<td class=n>").append(m == null ? "–" : c.unreliable ? "not counted" : money(m.net())).append("</tr>");
            }
            b.append("</table></div>");
        }

        int finished = s.rules().get(0).trades();
        b.append("<h2>Which exit rule works best?</h2><p>Every call is tested with all four rules. ")
                .append(finished).append(finished == 1 ? " finished call" : " finished calls").append(" so far, after charges.")
                .append(finished < 100 ? " That is too few to be sure, so treat differences as luck for now." : "").append("</p>")
                .append("<div class=scroll><table><tr><th>Exit rule<th class=n>Winners<th class=n>Average loss<th class=n>Longest losing streak<th class=n>Total result</tr>");
        for (RuleStats r : s.rules()) {
            b.append("<tr><td>").append(r.rule().label)
                    .append("<td class=n>").append(r.wins()).append(" of ").append(r.trades())
                    .append("<td class=n>").append(money(r.averageLoss()))
                    .append("<td class=n>").append(r.losingStreak())
                    .append("<td class=n>").append(money(r.net())).append("</tr>");
        }
        b.append("</table></div><h2>Latest messages</h2>");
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
        return b.append("</main></body></html>").toString();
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

    private static String esc(String s) {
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
            .up{color:var(--up)}.down{color:var(--down)}</style></head><body>
            """;
}
