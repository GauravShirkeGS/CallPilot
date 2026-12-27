package com.callpilot.app;

import com.callpilot.core.Contract;
import com.callpilot.core.ExitRule;
import com.callpilot.core.OptionType;
import com.callpilot.core.Position;
import com.callpilot.core.Stock;
import com.callpilot.core.Store;
import com.callpilot.core.TradeCall;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

public class JdbcStore implements Store {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public JdbcStore(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public void save(TradeCall c) {
        Contract o = c.contract;
        Stock s = c.stock;
        tx.execute(status -> {
            jdbc.update("""
                    INSERT INTO trade_call (id, trade_date, symbol, entry, stop_loss, target, exit_rule, trail, reason,
                                            raw_message, risk_budget, status, note, last_price, created_at, entry_above,
                                            instrument, underlying, strike, option_type, expiry, lot_size, exchange, token,
                                            unreliable)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO UPDATE
                    SET status = EXCLUDED.status, note = EXCLUDED.note, last_price = EXCLUDED.last_price,
                        unreliable = EXCLUDED.unreliable""",
                    c.id, Date.valueOf(c.tradeDate), c.symbol, c.entry, c.stopLoss, c.target, c.rule.name(), c.trail, c.reason,
                    c.rawMessage, c.riskBudget, c.status.name(), c.note, c.lastPrice, Timestamp.from(c.createdAt), c.entryAbove,
                    o == null ? "EQ" : "OPT", o == null ? null : o.underlying(), o == null ? null : o.strike(),
                    o == null ? null : o.type().name(), o == null ? null : Date.valueOf(o.expiry()), c.lotSize(),
                    o != null ? o.exchange() : s != null ? s.exchange() : null,
                    o != null ? o.token() : s != null ? s.token() : null, c.unreliable);
            List<Object[]> rows = c.positions.stream().map(p -> new Object[] {
                    p.id, c.id, p.main, p.rule.name(), p.quantity, p.openQuantity, p.buyPrice, p.initialStop, p.stop,
                    p.target, p.trail, p.high, p.halfBooked, p.gross, p.charges, p.exitReason,
                    p.closedAt == null ? null : Timestamp.from(p.closedAt), p.lotSize}).toList();
            jdbc.batchUpdate("""
                    INSERT INTO position (id, call_id, is_main, exit_rule, quantity, open_quantity, buy_price, initial_stop,
                                          stop, target, trail, high, half_booked, gross, charges, exit_reason, closed_at,
                                          lot_size)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO UPDATE
                    SET open_quantity = EXCLUDED.open_quantity, stop = EXCLUDED.stop, high = EXCLUDED.high,
                        half_booked = EXCLUDED.half_booked, gross = EXCLUDED.gross, charges = EXCLUDED.charges,
                        exit_reason = EXCLUDED.exit_reason, closed_at = EXCLUDED.closed_at""", rows);
            return null;
        });
    }

    @Override
    public List<TradeCall> loadCurrent(LocalDate today) {
        List<TradeCall> calls = jdbc.query("""
                SELECT * FROM trade_call c
                WHERE trade_date = ? OR status = 'WAITING'
                   OR EXISTS (SELECT 1 FROM position p WHERE p.call_id = c.id AND p.open_quantity > 0)
                ORDER BY created_at""", (rs, i) -> call(rs), Date.valueOf(today));
        for (TradeCall c : calls) {
            c.positions.addAll(jdbc.query("SELECT * FROM position WHERE call_id = ? ORDER BY is_main DESC, exit_rule",
                    (rs, i) -> position(rs), c.id));
            c.positions.forEach(p -> p.chargeKind = c.chargeKind());
        }
        return calls;
    }

    @Override
    public boolean isStopped() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT stopped FROM app_state WHERE id = 1", Boolean.class));
    }

    @Override
    public void setStopped(boolean stopped) {
        jdbc.update("UPDATE app_state SET stopped = ? WHERE id = 1", stopped);
    }

    @Override
    public List<RuleResult> ruleResults() {
        return jdbc.query("""
                SELECT p.exit_rule, p.gross - p.charges AS net
                FROM position p JOIN trade_call c ON c.id = p.call_id
                WHERE NOT p.is_main AND NOT c.unreliable
                  AND NOT EXISTS (SELECT 1 FROM position o WHERE o.call_id = c.id AND o.open_quantity > 0)
                ORDER BY c.created_at""",
                (rs, i) -> new RuleResult(ExitRule.valueOf(rs.getString("exit_rule")), rs.getBigDecimal("net")));
    }

    // ---- Message log ------------------------------------------------------------------------

    public record LoggedMessage(String body, Instant sentAt, Instant receivedAt, Double processingMs, String reply) {}

    /** Returns false when this message was already received before. */
    public boolean logMessage(long updateId, long senderId, String body, Instant sentAt, Instant receivedAt) {
        return jdbc.update("""
                INSERT INTO telegram_message (update_id, sender_id, body, sent_at, received_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
                updateId, senderId, body, Timestamp.from(sentAt), Timestamp.from(receivedAt)) == 1;
    }

    public void logReply(long updateId, double processingMs, String reply) {
        jdbc.update("UPDATE telegram_message SET processing_ms = ?, reply = ? WHERE update_id = ?", processingMs, reply, updateId);
    }

    public List<LoggedMessage> latestMessages() {
        return jdbc.query("SELECT * FROM telegram_message ORDER BY update_id DESC LIMIT 10", (rs, i) -> new LoggedMessage(
                rs.getString("body"), rs.getTimestamp("sent_at").toInstant(), rs.getTimestamp("received_at").toInstant(),
                rs.getBigDecimal("processing_ms") == null ? null : rs.getDouble("processing_ms"), rs.getString("reply")));
    }

    // ---- Channel posts ----------------------------------------------------------------------

    public record ChannelPost(long id, String kind, String body, Instant postedAt) {}

    public List<ChannelPost> newChannelPosts() {
        return jdbc.query("""
                SELECT id, kind, body, posted_at FROM channel_post_event
                WHERE id > (SELECT last_channel_event_id FROM app_state WHERE id = 1) AND kind IN ('NEW', 'EDIT')
                ORDER BY id LIMIT 50""", (rs, i) -> new ChannelPost(rs.getLong("id"), rs.getString("kind"),
                rs.getString("body"), rs.getTimestamp("posted_at").toInstant()));
    }

    public void markChannelPost(long id) {
        jdbc.update("UPDATE app_state SET last_channel_event_id = ? WHERE id = 1", id);
    }

    private static TradeCall call(ResultSet rs) throws SQLException {
        TradeCall c = new TradeCall();
        c.id = rs.getObject("id", UUID.class);
        c.tradeDate = rs.getDate("trade_date").toLocalDate();
        c.symbol = rs.getString("symbol");
        c.entry = rs.getBigDecimal("entry");
        c.entryAbove = rs.getBoolean("entry_above");
        c.stopLoss = rs.getBigDecimal("stop_loss");
        c.target = rs.getBigDecimal("target");
        c.rule = ExitRule.valueOf(rs.getString("exit_rule"));
        c.trail = rs.getBigDecimal("trail");
        c.reason = rs.getString("reason");
        c.rawMessage = rs.getString("raw_message");
        c.riskBudget = rs.getBigDecimal("risk_budget");
        c.status = TradeCall.Status.valueOf(rs.getString("status"));
        c.note = rs.getString("note");
        c.lastPrice = rs.getBigDecimal("last_price");
        c.createdAt = rs.getTimestamp("created_at").toInstant();
        c.unreliable = rs.getBoolean("unreliable");
        if (rs.getString("instrument").equals("EQ") && rs.getString("token") != null) {
            c.stock = new Stock(c.symbol, rs.getString("exchange"), rs.getString("token"), c.symbol + "-EQ", null);
        }
        if (rs.getString("instrument").equals("OPT")) {
            c.contract = new Contract(rs.getString("underlying"), rs.getBigDecimal("strike"),
                    OptionType.valueOf(rs.getString("option_type")), rs.getDate("expiry").toLocalDate(),
                    rs.getInt("lot_size"), rs.getString("exchange"), rs.getString("token"), c.symbol);
        }
        return c;
    }

    private static Position position(ResultSet rs) throws SQLException {
        Position p = new Position();
        p.id = rs.getObject("id", UUID.class);
        p.main = rs.getBoolean("is_main");
        p.rule = ExitRule.valueOf(rs.getString("exit_rule"));
        p.lotSize = rs.getInt("lot_size");
        p.quantity = rs.getInt("quantity");
        p.openQuantity = rs.getInt("open_quantity");
        p.buyPrice = rs.getBigDecimal("buy_price");
        p.initialStop = rs.getBigDecimal("initial_stop");
        p.stop = rs.getBigDecimal("stop");
        p.target = rs.getBigDecimal("target");
        p.trail = rs.getBigDecimal("trail");
        p.high = rs.getBigDecimal("high");
        p.halfBooked = rs.getBoolean("half_booked");
        p.gross = rs.getBigDecimal("gross");
        p.charges = rs.getBigDecimal("charges");
        p.exitReason = rs.getString("exit_reason");
        Timestamp closed = rs.getTimestamp("closed_at");
        p.closedAt = closed == null ? null : closed.toInstant();
        return p;
    }
}
