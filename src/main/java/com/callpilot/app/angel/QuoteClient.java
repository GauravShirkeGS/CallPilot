package com.callpilot.app.angel;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Angel One's market quote (POST .../market/v1/quote/, mode FULL), used for contracts that have not traded for a
 * while. FULL includes the last trade time and the best bid and ask. Prices here are in rupees, not paise.
 * At most 50 tokens per request (official MarketData page).
 */
public final class QuoteClient {
    public static final int MAX_TOKENS = 50;
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    /** For example "27-Dec-2026 10:15:02", Indian time. A time in another shape counts as unknown, so never fresh. */
    private static final DateTimeFormatter TRADE_TIME = new DateTimeFormatterBuilder().parseCaseInsensitive()
            .appendPattern("dd-MMM-uuuu HH:mm:ss").toFormatter(Locale.ENGLISH);
    /** Angel One's codes for an invalid, expired or missing session token. */
    private static final Set<String> SESSION_CODES = Set.of("AG8001", "AG8002", "AG8003");

    /** lastTrade and bestBid are null when Angel One did not send them. */
    public record Quote(String exchange, String token, BigDecimal ltp, Instant lastTrade, BigDecimal bestBid) {}

    /** Angel One no longer accepts the session. */
    public static final class SessionRejected extends IOException {
        SessionRejected(String message) {
            super(message);
        }
    }

    private final AngelHttp http;
    private final ZoneId zone;

    public QuoteClient(AngelHttp http, ZoneId zone) {
        this.http = http;
        this.zone = zone;
    }

    /** exchangeTokens: NSE, NFO or BFO to tokens. */
    public List<Quote> full(AngelSession session, Map<String, List<String>> exchangeTokens)
            throws IOException, InterruptedException {
        String body = JSON.writeValueAsString(Map.of("mode", "FULL", "exchangeTokens", exchangeTokens));
        AngelHttp.Response r = http.post(AngelEndpoints.QUOTE, session.jwt(), body);
        if (r.status() == 401) {
            throw new SessionRejected("HTTP 401");
        }
        if (r.status() >= 400) {
            throw new IOException("quote request answered HTTP " + r.status());
        }
        JsonNode json = JSON.readTree(r.body() == null ? "" : r.body());
        if (json == null || !json.path("status").asBoolean(false)) {
            String code = json == null ? "" : json.path("errorcode").asText("");
            String message = json == null ? "" : Secrets.mask(json.path("message").asText(""));
            if (SESSION_CODES.contains(code)) {
                throw new SessionRejected(code + " " + message);
            }
            throw new IOException("quote request refused " + code + " " + message);
        }
        return parse(json, zone);
    }

    static List<Quote> parse(JsonNode json, ZoneId zone) {
        List<Quote> out = new ArrayList<>();
        for (JsonNode q : json.path("data").path("fetched")) {
            BigDecimal ltp = decimal(q.path("ltp"));
            String token = q.path("symbolToken").asText("");
            if (ltp == null || ltp.signum() <= 0 || token.isEmpty()) {
                continue;
            }
            BigDecimal bid = null;
            JsonNode buys = q.path("depth").path("buy");
            if (buys.isArray() && !buys.isEmpty()) {
                bid = decimal(buys.get(0).path("price"));
                if (bid != null && bid.signum() <= 0) {
                    bid = null; // no buyer
                }
            }
            out.add(new Quote(q.path("exchange").asText(""), token, ltp, time(q.path("exchTradeTime").asText(""), zone), bid));
        }
        return out;
    }

    private static BigDecimal decimal(JsonNode n) {
        return n.isNumber() ? n.decimalValue().stripTrailingZeros() : null;
    }

    static Instant time(String text, ZoneId zone) {
        try {
            return LocalDateTime.parse(text.trim(), TRADE_TIME).atZone(zone).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
