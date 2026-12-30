package com.callpilot.app;

import com.callpilot.core.ChannelPost;
import com.callpilot.core.Claim;
import com.callpilot.core.Contract;
import com.callpilot.core.ExitRule;
import com.callpilot.core.OptionType;
import com.callpilot.core.PostLog;
import com.callpilot.core.Position;
import com.callpilot.core.Stock;
import com.callpilot.core.Store;
import com.callpilot.core.Tag;
import com.callpilot.core.TradeCall;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

public class JdbcStore implements Store, PostLog, com.callpilot.core.PostPrices {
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
                                            unreliable, entry_high, targets, tag, watch_only, watch_reason)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO UPDATE
                    SET status = EXCLUDED.status, note = EXCLUDED.note, last_price = EXCLUDED.last_price,
                        unreliable = EXCLUDED.unreliable""",
                    c.id, Date.valueOf(c.tradeDate), c.symbol, c.entry, c.stopLoss, c.target, c.rule.name(), c.trail, c.reason,
                    c.rawMessage, c.riskBudget, c.status.name(), c.note, c.lastPrice, Timestamp.from(c.createdAt), c.entryAbove,
                    o == null ? "EQ" : "OPT", o == null ? null : o.underlying(), o == null ? null : o.strike(),
                    o == null ? null : o.type().name(), o == null ? null : Date.valueOf(o.expiry()), c.lotSize(),
                    o != null ? o.exchange() : s != null ? s.exchange() : null,
                    o != null ? o.token() : s != null ? s.token() : null, c.unreliable, c.entryHigh,
                    c.targets.isEmpty() ? null : c.targets.stream().map(BigDecimal::toPlainString).collect(Collectors.joining("/")),
                    c.tag.name(), c.watchOnly, c.watchReason);
            jdbc.update("""
                    UPDATE trade_call SET posted_at = ?, bought_at = ?, days_to_expiry = ?, risk_to_sl = ?, reward_to_t1 = ?,
                        minutes_to_entry = ?, high_after_buy = ?, low_after_buy = ?, index_at_call = ?, index_move_15m = ?,
                        active_at = ?, wait_at = ?, not_active_at = ?, plan_qty = ?, max_buy = ?, cross_below = ?, sl_update_to = ?, sl_update_at = ?,
                        repeat_of = ?, deleted_at = ?
                    WHERE id = ?""",
                    c.postedAt == null ? null : Timestamp.from(c.postedAt), c.boughtAt == null ? null : Timestamp.from(c.boughtAt),
                    c.daysToExpiry, c.riskToSl, c.rewardToT1, c.minutesToEntry, c.highAfterBuy, c.lowAfterBuy, c.indexAtCall,
                    c.indexMove15m, ts(c.activeAt), ts(c.waitAt), ts(c.notActiveAt), c.planQty, c.maxBuy, c.crossBelow, c.slUpdateTo, ts(c.slUpdateAt),
                    c.repeatOf, ts(c.deletedAt), c.id);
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
            c.positions.forEach(p -> {
                p.chargeKind = c.chargeKind();
                p.targets = c.targets == null || c.targets.isEmpty() ? List.of(p.target) : List.copyOf(c.targets);
            });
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

    /** Finished option calls of every day, account and watch-only, UNRELIABLE ones too, with their positions. */
    public List<TradeCall> finishedOptionCalls() {
        List<TradeCall> calls = jdbc.query("""
                SELECT * FROM trade_call WHERE status = 'CLOSED' AND instrument = 'OPT'
                AND EXISTS (SELECT 1 FROM position p WHERE p.call_id = trade_call.id) ORDER BY created_at""",
                (rs, i) -> call(rs));
        for (TradeCall c : calls) {
            c.positions.addAll(jdbc.query("SELECT * FROM position WHERE call_id = ? ORDER BY is_main DESC, exit_rule",
                    (rs, i) -> position(rs), c.id));
            c.positions.forEach(p -> {
                p.chargeKind = c.chargeKind();
                p.targets = c.targets == null || c.targets.isEmpty() ? List.of(p.target) : List.copyOf(c.targets);
            });
        }
        return calls;
    }

    /** Every call of one day, account and watch-only, with its positions. */
    public List<TradeCall> callsOf(LocalDate day) {
        List<TradeCall> calls = jdbc.query("SELECT * FROM trade_call WHERE trade_date = ? ORDER BY created_at",
                (rs, i) -> call(rs), Date.valueOf(day));
        for (TradeCall c : calls) {
            c.positions.addAll(jdbc.query("SELECT * FROM position WHERE call_id = ? ORDER BY is_main DESC, exit_rule",
                    (rs, i) -> position(rs), c.id));
            c.positions.forEach(p -> {
                p.chargeKind = c.chargeKind();
                p.targets = c.targets == null || c.targets.isEmpty() ? List.of(p.target) : List.copyOf(c.targets);
            });
        }
        return calls;
    }

    /** For each call of the day: the lowest "from" and highest "to" the channel claimed in updates to its post. */
    public java.util.Map<UUID, com.callpilot.core.DailySummary.ClaimRange> claimsOf(LocalDate day) {
        java.util.Map<UUID, com.callpilot.core.DailySummary.ClaimRange> claims = new java.util.HashMap<>();
        jdbc.query("""
                SELECT c.call_id, min(l.claim_from) AS claim_from, max(l.claim_to) AS claim_to
                FROM channel_post_result c
                JOIN trade_call t ON t.id = c.call_id
                JOIN channel_post_result l ON l.linked_event_id = c.event_id
                WHERE t.trade_date = ? AND l.claim_from IS NOT NULL AND l.claim_to IS NOT NULL
                GROUP BY c.call_id""", rs -> {
            claims.put(rs.getObject("call_id", UUID.class), new com.callpilot.core.DailySummary.ClaimRange(
                    rs.getBigDecimal("claim_from"), rs.getBigDecimal("claim_to")));
        }, Date.valueOf(day));
        return claims;
    }

    /** The day's refused and watch-only posts (India time), oldest first. */
    public List<com.callpilot.core.DailySummary.Skipped> skippedOf(LocalDate day) {
        return jdbc.query("""
                SELECT decision, reason FROM channel_post_result
                WHERE decision IN ('REFUSED', 'WATCH ONLY') AND (posted_at AT TIME ZONE 'Asia/Kolkata')::date = ?
                ORDER BY event_id""",
                (rs, i) -> new com.callpilot.core.DailySummary.Skipped(rs.getString(1), rs.getString(2)), Date.valueOf(day));
    }

    @Override
    public void save(com.callpilot.core.PostPrices.Check c) {
        jdbc.update("""
                INSERT INTO post_price (event_id, call_id, symbol, post, posted_at, price_at_post, later_at, price_later)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING""",
                c.eventId(), c.callId(), c.symbol(), c.post(), ts(c.postedAt()), c.atPost(), ts(c.laterAt()), c.later());
    }

    /** Our prices at the channel's posts about these calls, oldest first. */
    public List<com.callpilot.core.PostPrices.Check> postPrices(UUID callId) {
        return jdbc.query("SELECT * FROM post_price WHERE call_id = ? ORDER BY posted_at, event_id",
                (rs, i) -> new com.callpilot.core.PostPrices.Check(rs.getLong("event_id"), rs.getObject("call_id", UUID.class),
                        rs.getString("symbol"), rs.getString("post"), instant(rs.getTimestamp("posted_at")),
                        rs.getBigDecimal("price_at_post"), instant(rs.getTimestamp("later_at")), rs.getBigDecimal("price_later")),
                callId);
    }

    /** The call's saved live prices (the tape), oldest first. */
    public List<com.callpilot.core.ClaimCheck.Tick> ticks(UUID callId) {
        return jdbc.query("SELECT at, price FROM price_tick WHERE call_id = ? ORDER BY at, id",
                (rs, i) -> new com.callpilot.core.ClaimCheck.Tick(rs.getTimestamp(1).toInstant(), rs.getBigDecimal(2)), callId);
    }

    /** The channel's updates linked to this call's post, oldest first. */
    public List<com.callpilot.core.ClaimCheck.Post> claimPosts(UUID callId) {
        return jdbc.query("""
                SELECT u.posted_at, u.understood, u.claim_price, u.claim_from, u.claim_to, u.claim_targets_done,
                       u.claim_all_targets, u.claim_sl_hit
                FROM channel_post_result c JOIN channel_post_result u ON u.linked_event_id = c.event_id
                WHERE c.call_id = ? AND u.kind = 'UPDATE' ORDER BY u.posted_at, u.event_id""",
                (rs, i) -> new com.callpilot.core.ClaimCheck.Post(rs.getTimestamp("posted_at").toInstant(),
                        rs.getString("understood"), rs.getBigDecimal("claim_price"), rs.getBigDecimal("claim_from"),
                        rs.getBigDecimal("claim_to"), (Integer) rs.getObject("claim_targets_done", Integer.class),
                        rs.getBoolean("claim_all_targets"), rs.getBoolean("claim_sl_hit")), callId);
    }

    /** Every day with a call, oldest first. */
    public List<LocalDate> tradeDays() {
        return jdbc.query("SELECT DISTINCT trade_date FROM trade_call ORDER BY trade_date", (rs, i) -> rs.getDate(1).toLocalDate());
    }

    /** The day the paper account's rules changed (V14), or null. */
    /** From this day the account's exit rule is SAFE_LOCK; null while not switched (owner approves first). */
    public LocalDate safeLockFrom() {
        Date d = jdbc.queryForObject("SELECT safe_lock_from FROM app_state WHERE id = 1", Date.class);
        return d == null ? null : d.toLocalDate();
    }

    public LocalDate rulesFrom() {
        Date d = jdbc.queryForObject("SELECT rules_from FROM app_state WHERE id = 1", Date.class);
        return d == null ? null : d.toLocalDate();
    }

    /** (trade date, result after charges) of every closed account trade, UNRELIABLE ones left out. */
    public List<java.util.Map.Entry<LocalDate, BigDecimal>> accountResults() {
        return jdbc.query("""
                SELECT c.trade_date, p.gross - p.charges AS net FROM position p JOIN trade_call c ON c.id = p.call_id
                WHERE p.is_main AND NOT c.watch_only AND NOT c.unreliable AND p.open_quantity = 0 ORDER BY c.created_at""",
                (rs, i) -> java.util.Map.entry(rs.getDate(1).toLocalDate(), rs.getBigDecimal(2)));
    }

    public LocalDate summaryDay() {
        Date d = jdbc.queryForObject("SELECT summary_day FROM app_state WHERE id = 1", Date.class);
        return d == null ? null : d.toLocalDate();
    }

    public void setSummaryDay(LocalDate day) {
        jdbc.update("UPDATE app_state SET summary_day = ? WHERE id = 1", Date.valueOf(day));
    }

    /** When reader.py last confirmed it is connected to Telegram, if ever. */
    public Optional<Instant> readerHeartbeat() {
        return jdbc.query("SELECT beat_at FROM reader_heartbeat WHERE id = 1",
                rs -> rs.next() ? Optional.of(rs.getTimestamp(1).toInstant()) : Optional.<Instant>empty());
    }

    /** When the last new channel post was recorded, if ever. Shown on its own, never used as the reader's health. */
    public Optional<Instant> lastPostAt() {
        Timestamp t = jdbc.queryForObject("SELECT max(recorded_at) FROM channel_post_event WHERE kind = 'NEW'", Timestamp.class);
        return Optional.ofNullable(t).map(Timestamp::toInstant);
    }

    public Instant aliveAt() {
        Timestamp t = jdbc.queryForObject("SELECT alive_at FROM app_state WHERE id = 1", Timestamp.class);
        return t == null ? null : t.toInstant();
    }

    public void setAliveAt(Instant at) {
        jdbc.update("UPDATE app_state SET alive_at = ? WHERE id = 1", Timestamp.from(at));
    }

    public LocalDate readyDay() {
        Date d = jdbc.queryForObject("SELECT ready_day FROM app_state WHERE id = 1", Date.class);
        return d == null ? null : d.toLocalDate();
    }

    public void setReadyDay(LocalDate day) {
        jdbc.update("UPDATE app_state SET ready_day = ? WHERE id = 1", Date.valueOf(day));
    }

    /** Throws when the database cannot be reached. */
    public void ping() {
        jdbc.queryForObject("SELECT 1", Integer.class);
    }

    @Override
    public boolean isPaused() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT paused FROM app_state WHERE id = 1", Boolean.class));
    }

    @Override
    public void setPaused(boolean paused) {
        jdbc.update("UPDATE app_state SET paused = ? WHERE id = 1", paused);
    }

    @Override
    public BigDecimal accountResultBefore(LocalDate day) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(p.gross - p.charges), 0) FROM position p JOIN trade_call c ON c.id = p.call_id
                WHERE p.is_main AND c.status = 'CLOSED' AND NOT c.watch_only AND NOT c.unreliable AND c.trade_date < ?""",
                BigDecimal.class, Date.valueOf(day));
    }

    @Override
    public List<RuleResult> ruleResults() {
        return jdbc.query("""
                SELECT p.exit_rule, p.gross - p.charges AS net, c.watch_only, c.tag, p.closed_at,
                       c.repeat_of IS NOT NULL AS repeat
                FROM position p JOIN trade_call c ON c.id = p.call_id
                WHERE NOT p.is_main AND NOT c.unreliable AND p.open_quantity = 0
                ORDER BY p.closed_at, c.created_at""",
                (rs, i) -> {
                    Timestamp closed = rs.getTimestamp("closed_at");
                    return new RuleResult(ExitRule.valueOf(rs.getString("exit_rule")), rs.getBigDecimal("net"),
                            rs.getBoolean("watch_only"), Tag.valueOf(rs.getString("tag")),
                            closed == null ? null : closed.toInstant(), rs.getBoolean("repeat"));
                });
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

    /** New posts to act on. HISTORY posts (loaded later by "reader.py history") are never returned, so never traded. */
    public List<ChannelPost> newChannelPosts() {
        return jdbc.query("""
                SELECT id, channel_id, message_id, reply_to_id, kind, body, posted_at FROM channel_post_event
                WHERE id > (SELECT last_channel_event_id FROM app_state WHERE id = 1) AND kind IN ('NEW', 'EDIT', 'DELETE')
                ORDER BY id LIMIT 50""", (rs, i) -> post(rs));
    }

    static ChannelPost post(ResultSet rs) throws SQLException {
        // wasNull() must be read right after reply_to_id: read later it said "not a reply" was a reply to message 0,
        // so split-call parts were never joined (30 Dec 2026).
        long reply = rs.getLong("reply_to_id");
        Long replyTo = rs.wasNull() ? null : reply;
        Timestamp posted = rs.getTimestamp("posted_at");
        return new ChannelPost(rs.getLong("id"), rs.getLong("channel_id"), rs.getLong("message_id"),
                replyTo, rs.getString("kind"), rs.getString("body"), posted == null ? null : posted.toInstant());
    }

    // ---- What was decided for each post (PostLog) ---------------------------------------------

    /** A channel post with what was understood, the decision and the reason, for the dashboard. */
    public record PostRow(Instant postedAt, String text, String kind, String tag, String understood, String decision,
                          String reason, String claim, boolean linked) {}

    /** The newest channel posts and what was decided for each. */
    public List<PostRow> latestPosts(int limit) {
        return jdbc.query("""
                SELECT r.posted_at, e.body, r.kind, r.tag, r.understood, r.decision, r.reason, r.claim_summary,
                       r.linked_event_id IS NOT NULL AS linked
                FROM channel_post_result r JOIN channel_post_event e ON e.id = r.event_id
                ORDER BY r.event_id DESC LIMIT ?""", (rs, i) -> {
            Timestamp posted = rs.getTimestamp("posted_at");
            return new PostRow(posted == null ? null : posted.toInstant(), rs.getString("body"), rs.getString("kind"),
                    rs.getString("tag"), rs.getString("understood"), rs.getString("decision"), rs.getString("reason"),
                    rs.getString("claim_summary"), rs.getBoolean("linked"));
        }, limit);
    }

    @Override
    public void save(PostLog.Entry e) {
        ChannelPost p = e.post();
        Claim c = e.claim();
        jdbc.update("""
                INSERT INTO channel_post_result (event_id, channel_id, message_id, posted_at, kind, tag, understood, decision,
                                                 reason, call_id, linked_event_id, claim_summary, claim_price, claim_from,
                                                 claim_to, claim_targets_done, claim_all_targets, claim_sl_hit, claim_sl_update)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING""",
                p.eventId(), p.channelId(), p.messageId(), p.postedAt() == null ? null : Timestamp.from(p.postedAt()),
                e.kind(), e.tag() == null ? null : e.tag().name(), e.understood(), e.decision(), e.reason(), e.callId(),
                e.linkedEvent(), c == null ? null : c.summary(), c == null ? null : c.price(), c == null ? null : c.from(),
                c == null ? null : c.to(), c == null ? null : c.targetsDone(), c == null ? null : c.allTargets(),
                c == null ? null : c.slHit(), c == null ? null : c.slUpdate());
    }

    @Override
    public Optional<Long> callEvent(long channelId, long messageId) {
        return jdbc.query("""
                SELECT event_id FROM channel_post_result WHERE channel_id = ? AND message_id = ? AND kind IN ('CALL', 'REFUSED')
                ORDER BY event_id LIMIT 1""", (rs, i) -> rs.getLong(1), channelId, messageId).stream().findFirst();
    }

    @Override
    public void finish(long eventId, String kind, Tag tag, String understood, String decision, String reason, UUID callId) {
        jdbc.update("""
                UPDATE channel_post_result SET kind = ?, tag = ?, understood = ?, decision = ?, reason = ?, call_id = ?
                WHERE event_id = ?""", kind, tag == null ? null : tag.name(), understood, decision, reason, callId, eventId);
    }

    /** Split calls still waiting for their parts when the app stopped: refused, nothing was bought. */
    public int refuseUnfinishedSplits() {
        return jdbc.update("""
                UPDATE channel_post_result SET kind = 'REFUSED', decision = 'REFUSED',
                    reason = 'split call: the app restarted before its target and stop loss were both known'
                WHERE decision = 'WAITING FOR PARTS'""");
    }

    @Override
    public Optional<UUID> callOf(long eventId) {
        return jdbc.query("SELECT call_id FROM channel_post_result WHERE event_id = ? AND call_id IS NOT NULL",
                (rs, i) -> rs.getObject(1, UUID.class), eventId).stream().findFirst();
    }

    @Override
    public List<Long> callEvents(long channelId, Instant from, Instant upTo) {
        return jdbc.query("""
                SELECT event_id FROM channel_post_result WHERE channel_id = ? AND kind IN ('CALL', 'REFUSED')
                  AND posted_at >= ? AND posted_at <= ? ORDER BY posted_at, event_id""",
                (rs, i) -> rs.getLong(1), channelId, Timestamp.from(from), Timestamp.from(upTo));
    }

    @Override
    public Optional<PostLog.Original> original(long channelId, long messageId) {
        return jdbc.query("""
                SELECT r.event_id, r.call_id, r.kind, r.decision FROM channel_post_result r
                JOIN channel_post_event e ON e.id = r.event_id
                WHERE e.channel_id = ? AND e.message_id = ? AND e.kind IN ('NEW', 'HISTORY') ORDER BY e.id LIMIT 1""",
                (rs, i) -> new PostLog.Original(rs.getLong("event_id"), rs.getObject("call_id", java.util.UUID.class),
                        rs.getString("kind"), rs.getString("decision")), channelId, messageId).stream().findFirst();
    }

    @Override
    public void markDeleted(long eventId, Instant at) {
        jdbc.update("UPDATE channel_post_result SET deleted_at = COALESCE(deleted_at, ?) WHERE event_id = ?",
                Timestamp.from(at), eventId);
    }

    /** Calls whose post the channel deleted, with their positions. They are never removed. */
    public List<TradeCall> deletedCalls() {
        List<TradeCall> calls = jdbc.query("SELECT * FROM trade_call WHERE deleted_at IS NOT NULL ORDER BY created_at",
                (rs, i) -> call(rs));
        for (TradeCall c : calls) {
            c.positions.addAll(jdbc.query("SELECT * FROM position WHERE call_id = ? ORDER BY is_main DESC, exit_rule",
                    (rs, i) -> position(rs), c.id));
            c.positions.forEach(p -> {
                p.chargeKind = c.chargeKind();
                p.targets = c.targets == null || c.targets.isEmpty() ? List.of(p.target) : List.copyOf(c.targets);
            });
        }
        return calls;
    }

    /** Saved channel posts from before a day, in the channel's order, read as new posts (for older history only). */
    public List<ChannelPost> postsBefore(LocalDate day) {
        return jdbc.query("""
                SELECT id, channel_id, message_id, reply_to_id, 'NEW' AS kind, body, posted_at FROM channel_post_event
                WHERE kind IN ('NEW', 'HISTORY') AND posted_at < ? ORDER BY channel_id, message_id, id""",
                (rs, i) -> post(rs), Timestamp.from(day.atStartOfDay(PostLog.IST).toInstant()));
    }

    public void markChannelPost(long id) {
        jdbc.update("UPDATE app_state SET last_channel_event_id = ? WHERE id = 1", id);
    }

    private static Timestamp ts(Instant t) {
        return t == null ? null : Timestamp.from(t);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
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
        c.entryHigh = rs.getBigDecimal("entry_high");
        String targets = rs.getString("targets");
        c.targets = targets == null ? new java.util.ArrayList<>(List.of(c.target))
                : Arrays.stream(targets.split("/")).map(BigDecimal::new).collect(Collectors.toCollection(java.util.ArrayList::new));
        c.tag = Tag.valueOf(rs.getString("tag"));
        c.watchOnly = rs.getBoolean("watch_only");
        c.watchReason = rs.getString("watch_reason");
        Timestamp posted = rs.getTimestamp("posted_at");
        c.postedAt = posted == null ? null : posted.toInstant();
        Timestamp bought = rs.getTimestamp("bought_at");
        c.boughtAt = bought == null ? null : bought.toInstant();
        int days = rs.getInt("days_to_expiry");
        c.daysToExpiry = rs.wasNull() ? null : days;
        c.riskToSl = rs.getBigDecimal("risk_to_sl");
        c.rewardToT1 = rs.getBigDecimal("reward_to_t1");
        c.minutesToEntry = rs.getBigDecimal("minutes_to_entry");
        c.highAfterBuy = rs.getBigDecimal("high_after_buy");
        c.lowAfterBuy = rs.getBigDecimal("low_after_buy");
        c.indexAtCall = rs.getBigDecimal("index_at_call");
        c.indexMove15m = rs.getBigDecimal("index_move_15m");
        c.activeAt = instant(rs.getTimestamp("active_at"));
        c.waitAt = instant(rs.getTimestamp("wait_at"));
        c.notActiveAt = instant(rs.getTimestamp("not_active_at"));
        c.planQty = (Integer) rs.getObject("plan_qty");
        c.maxBuy = rs.getBigDecimal("max_buy");
        c.crossBelow = rs.getBoolean("cross_below");
        c.slUpdateTo = rs.getBigDecimal("sl_update_to");
        c.slUpdateAt = instant(rs.getTimestamp("sl_update_at"));
        c.repeatOf = rs.getObject("repeat_of", java.util.UUID.class);
        c.deletedAt = instant(rs.getTimestamp("deleted_at"));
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
