package com.callpilot.core;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Calls whose post the channel deleted (owner, 30 Dec 2026). They are never removed from our records: each keeps our
 * real result (the account's trade, or the 1-lot T1 test of a watch-only call) and when it was deleted, so the
 * dashboard can show how many winning and losing calls the channel deleted, and how long after the result.
 */
public final class DeletedCalls {
    /** resultAt null: no result yet when it was deleted, or never bought. minutesAfter null when deleted before the result. */
    public record Row(TradeCall call, BigDecimal result, Instant resultAt, Instant deletedAt, Long minutesAfter) {}

    public record Summary(List<Row> rows, int winning, int losing, int beforeResult, int neverBought) {}

    private DeletedCalls() {
    }

    public static Summary of(List<TradeCall> deleted) {
        List<Row> rows = new ArrayList<>();
        int win = 0, loss = 0, before = 0, never = 0;
        for (TradeCall c : deleted) {
            if (c.deletedAt == null) {
                continue;
            }
            Position p = c.main() != null ? c.main()
                    : c.positions.stream().filter(x -> !x.main && x.rule == ExitRule.T1).findFirst().orElse(null);
            BigDecimal result = p == null || p.isOpen() ? null : p.net();
            Instant resultAt = result == null ? null : p.closedAt;
            Long minutes = resultAt == null || c.deletedAt.isBefore(resultAt) ? null
                    : Duration.between(resultAt, c.deletedAt).toMinutes();
            rows.add(new Row(c, result, resultAt, c.deletedAt, minutes));
            if (p == null) {
                never++;
            } else if (result != null && result.signum() > 0) {
                win++;
            } else if (result != null) {
                loss++;
            }
            if (p != null && (resultAt == null || c.deletedAt.isBefore(resultAt))) {
                before++;
            }
        }
        return new Summary(rows, win, loss, before, never);
    }
}
