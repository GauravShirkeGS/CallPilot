package com.callpilot.app.angel;

import com.callpilot.core.CandleReplay;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Angel One's historical candles (POST .../historical/v1/getCandleData), read only. Each candle is
 * [time, open, high, low, close, volume]; the time is the minute it starts, Indian time. Used only by CallPilotCandles.
 */
public final class CandleClient {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final AngelHttp http;

    public CandleClient(AngelHttp http) {
        this.http = http;
    }

    /** 1-minute candles of one contract from "from" to "to" (Indian time). The raw answer is returned too, to keep. */
    public record Answer(List<CandleReplay.Candle> candles, String raw) {}

    public Answer oneMinute(AngelSession session, String exchange, String token, LocalDateTime from, LocalDateTime to)
            throws IOException, InterruptedException {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("exchange", exchange);
        body.put("symboltoken", token);
        body.put("interval", "ONE_MINUTE");
        body.put("fromdate", WHEN.format(from));
        body.put("todate", WHEN.format(to));
        AngelHttp.Response r = http.post(AngelEndpoints.CANDLES, session.jwt(), JSON.writeValueAsString(body));
        if (r.status() >= 400) {
            throw new IOException("candle request answered HTTP " + r.status());
        }
        JsonNode json = JSON.readTree(r.body() == null ? "" : r.body());
        if (json == null || !json.path("status").asBoolean(false)) {
            String code = json == null ? "" : json.path("errorcode").asText("");
            String message = json == null ? "" : Secrets.mask(json.path("message").asText(""));
            throw new IOException("candle request refused " + code + " " + message);
        }
        return new Answer(parse(json), r.body());
    }

    static List<CandleReplay.Candle> parse(JsonNode json) {
        List<CandleReplay.Candle> out = new ArrayList<>();
        for (JsonNode c : json.path("data")) {
            if (!c.isArray() || c.size() < 5) {
                continue;
            }
            out.add(new CandleReplay.Candle(OffsetDateTime.parse(c.get(0).asText()).toInstant(), c.get(1).decimalValue(),
                    c.get(2).decimalValue(), c.get(3).decimalValue(), c.get(4).decimalValue()));
        }
        return out;
    }
}
