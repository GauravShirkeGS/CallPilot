package com.callpilot.app.angel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * One login or logout request. A login answer is sorted into three kinds:
 * OK; REJECTED when Angel One answered and refused the client code, PIN, TOTP or API key (counts as a failed login);
 * RETRY for network errors, timeouts, rate limits and server errors (does not count).
 */
public final class AngelLogin {
    private static final Logger LOG = Logger.getLogger(AngelLogin.class.getName());
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Angel One's "Something went wrong, please try after some time" (AB1004) is a server problem, not a refusal. */
    private static final Set<String> SERVER_ERROR_CODES = Set.of("AB1004");

    public enum Kind { OK, REJECTED, RETRY }

    /** message is already masked. session is set only for OK. */
    public record Result(Kind kind, String message, AngelSession session) {}

    private final AngelHttp http;
    private final Clock clock;

    public AngelLogin(AngelHttp http, Clock clock) {
        this.http = http;
        this.clock = clock;
    }

    public Result login() {
        AngelCredentials c = http.credentials();
        String code;
        try {
            code = Totp.code(c.totpSecret(), clock.instant().getEpochSecond());
        } catch (IllegalArgumentException e) {
            return new Result(Kind.REJECTED, Secrets.mask(e.getMessage()), null);
        }
        Secrets.register(code);
        Map<String, String> body = new LinkedHashMap<>();
        body.put("clientcode", c.clientCode());
        body.put("password", c.pin());
        body.put("totp", code);
        AngelHttp.Response r;
        try {
            r = http.post(AngelEndpoints.LOGIN, null, JSON.writeValueAsString(body));
        } catch (IOException e) {
            return new Result(Kind.RETRY, "network error: " + Secrets.describe(e), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(Kind.RETRY, "interrupted", null);
        }
        return read(r, clock.instant());
    }

    static Result read(AngelHttp.Response r, java.time.Instant now) {
        if (r.status() >= 500 || r.status() == 403 || r.status() == 429) {
            return new Result(Kind.RETRY, "Angel One answered HTTP " + r.status(), null);
        }
        JsonNode json;
        try {
            json = JSON.readTree(r.body() == null ? "" : r.body());
        } catch (IOException e) {
            return new Result(Kind.RETRY, "Angel One sent an answer that is not JSON (HTTP " + r.status() + ")", null);
        }
        if (json == null || !json.isObject()) {
            return new Result(Kind.RETRY, "Angel One sent an empty answer (HTTP " + r.status() + ")", null);
        }
        String errorCode = json.path("errorcode").asText("");
        String message = Secrets.mask(json.path("message").asText(""));
        if (json.path("status").asBoolean(false)) {
            JsonNode data = json.path("data");
            String jwt = data.path("jwtToken").asText("");
            String feed = data.path("feedToken").asText("");
            Secrets.register(data.path("refreshToken").asText(""));
            if (jwt.isEmpty() || feed.isEmpty()) {
                return new Result(Kind.RETRY, "the login answer had no session token", null);
            }
            return new Result(Kind.OK, "OK", new AngelSession(jwt, feed, now));
        }
        String text = "Angel One refused the login" + (errorCode.isEmpty() ? "" : " (" + errorCode + ")")
                + (message.isEmpty() ? "" : ": " + message);
        if (SERVER_ERROR_CODES.contains(errorCode)) {
            return new Result(Kind.RETRY, text, null);
        }
        return new Result(Kind.REJECTED, text, null);
    }

    /** Ends the session. Failures are only logged: the session ends at midnight anyway. */
    public void logout(AngelSession session) {
        try {
            AngelHttp.Response r = http.post(AngelEndpoints.LOGOUT, session.jwt(),
                    JSON.writeValueAsString(Map.of("clientcode", http.credentials().clientCode())));
            LOG.info("Angel One logout: HTTP " + r.status());
        } catch (IOException e) {
            LOG.warning("Angel One logout failed: " + Secrets.describe(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
