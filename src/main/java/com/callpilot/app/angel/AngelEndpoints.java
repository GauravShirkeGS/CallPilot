package com.callpilot.app.angel;

import java.util.Set;

/**
 * Every Angel One SmartAPI path CallPilot may call: login, logout, market quotes and historical candles. Nothing else. There are no order,
 * GTT, funds, holdings or positions paths here, and AngelHttp refuses any path that is not in ALLOWED. Paths are from
 * the official docs at https://smartapi.angelone.in/docs (User and MarketData pages), checked 27 Dec 2026.
 */
public final class AngelEndpoints {
    public static final String DEFAULT_API = "https://apiconnect.angelone.in";
    /** WebSocket 2.0 (SmartStream), market data only. */
    public static final String DEFAULT_STREAM = "wss://smartapisocket.angelone.in/smart-stream";

    public static final String LOGIN = "/rest/auth/angelbroking/user/v1/loginByPassword";
    public static final String LOGOUT = "/rest/secure/angelbroking/user/v1/logout";
    public static final String QUOTE = "/rest/secure/angelbroking/market/v1/quote/";
    /**
     * Historical 1-minute candles (owner, 30 Dec 2026), read only, for the CallPilotCandles command the owner runs from
     * STS. Official docs: Historical API page.
     */
    public static final String CANDLES = "/rest/secure/angelbroking/historical/v1/getCandleData";

    public static final Set<String> ALLOWED = Set.of(LOGIN, LOGOUT, QUOTE, CANDLES);

    private AngelEndpoints() {
    }

    /** Throws for any path that is not on the allowlist. */
    public static void check(String path) {
        if (!ALLOWED.contains(path)) {
            throw new IllegalArgumentException("Refused: " + path + " is not an allowed Angel One path."
                    + " CallPilot only logs in, logs out and reads market data.");
        }
    }
}
