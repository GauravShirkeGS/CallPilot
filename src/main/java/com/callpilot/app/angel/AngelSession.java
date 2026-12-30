package com.callpilot.app.angel;

import java.time.Instant;

/** One day's login. Kept in memory only; Angel One ends it at midnight. toString never shows the tokens. */
public record AngelSession(String jwt, String feedToken, Instant createdAt) {
    public AngelSession {
        Secrets.register(jwt);
        Secrets.register(feedToken);
    }

    @Override
    public String toString() {
        return "AngelSession[created " + createdAt + "]";
    }
}
