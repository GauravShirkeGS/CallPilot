package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The price tape's writer: record() only queues; flush() writes in batches; a failed batch never throws. */
class JdbcPriceTapeTest {
    private static final Instant AT = Instant.parse("2026-12-28T04:30:00Z");

    @Test
    void recordOnlyQueuesAndFlushWritesInBatches() {
        List<Integer> batches = new ArrayList<>();
        JdbcPriceTape tape = new JdbcPriceTape(batch -> batches.add(batch.size()), false);
        UUID id = UUID.randomUUID();
        for (int i = 0; i < JdbcPriceTape.BATCH + 5; i++) {
            tape.record(id, "S82700", BigDecimal.valueOf(100 + i), AT);
        }
        assertEquals(List.of(), batches);
        assertEquals(JdbcPriceTape.BATCH + 5, tape.queued());
        tape.flush();
        assertEquals(List.of(JdbcPriceTape.BATCH, 5), batches);
        assertEquals(0, tape.queued());
    }

    @Test
    void aDatabaseErrorDropsTheBatchWithoutThrowingAndCloseFlushesTheRest() {
        List<JdbcPriceTape.Tick> written = new ArrayList<>();
        boolean[] down = {true};
        JdbcPriceTape tape = new JdbcPriceTape(batch -> {
            if (down[0]) {
                throw new IllegalStateException("database down");
            }
            written.addAll(batch);
        }, false);
        UUID id = UUID.randomUUID();
        tape.record(id, "S82700", new BigDecimal("161"), AT);
        tape.flush();
        down[0] = false;
        tape.record(id, "S82700", new BigDecimal("162"), AT);
        tape.close();
        assertEquals(1, written.size());
        assertEquals(new BigDecimal("162"), written.get(0).price());
    }
}
