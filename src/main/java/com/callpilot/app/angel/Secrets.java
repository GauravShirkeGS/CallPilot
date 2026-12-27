package com.callpilot.app.angel;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hides private values in every text that may be logged or shown. The four ANGEL_ values, the session tokens and each
 * TOTP code are registered as soon as they are known, and mask() replaces each of them with ***.
 */
public final class Secrets {
    private static final Set<String> VALUES = ConcurrentHashMap.newKeySet();

    private Secrets() {
    }

    public static void register(String value) {
        if (value != null && value.length() >= 4) {
            VALUES.add(value);
        }
    }

    public static String mask(String text) {
        if (text == null) {
            return null;
        }
        String out = text;
        for (String v : VALUES) {
            out = out.replace(v, "***");
        }
        return out;
    }

    /** "IOException: ..." with every private value hidden. */
    public static String describe(Throwable e) {
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message == null ? "" : ": " + mask(message));
    }

    /** Only the last two characters, for example ****34. */
    public static String last2(String value) {
        if (value == null || value.length() < 2) {
            return "****";
        }
        return "****" + value.substring(value.length() - 2);
    }

    /** For tests only. */
    static void clearForTests() {
        VALUES.clear();
    }
}
