package com.callpilot.app.angel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.callpilot.core.CandleReplay;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CandleClientTest {
    @Test
    void readsAngelOnesCandles() throws Exception {
        String body = "{\"status\":true,\"message\":\"SUCCESS\",\"errorcode\":\"\",\"data\":["
                + "[\"2026-12-30T09:34:00+05:30\",420.5,425,418.05,424],[\"2026-12-30T09:35:00+05:30\",424,450,423,449]]}";
        List<CandleReplay.Candle> c = CandleClient.parse(new ObjectMapper()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(body));
        assertEquals(2, c.size());
        assertEquals(Instant.parse("2026-12-30T04:04:00Z"), c.get(0).start());
        assertEquals(0, new BigDecimal("418.05").compareTo(c.get(0).low()));
        assertEquals(0, new BigDecimal("449").compareTo(c.get(1).close()));
    }
}
