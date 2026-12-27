package com.callpilot.app.angel;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The four values you set yourself as environment variables. Only these four names are ever read; the environment
 * is never listed. The values are registered with Secrets at once, so they are masked everywhere.
 */
public final class AngelCredentials {
    public static final List<String> NAMES = List.of("ANGEL_API_KEY", "ANGEL_CLIENT_CODE", "ANGEL_PIN", "ANGEL_TOTP_SECRET");

    private final String apiKey;
    private final String clientCode;
    private final String pin;
    private final String totpSecret;

    public AngelCredentials(String apiKey, String clientCode, String pin, String totpSecret) {
        this.apiKey = apiKey;
        this.clientCode = clientCode;
        this.pin = pin;
        this.totpSecret = totpSecret;
        Secrets.register(apiKey);
        Secrets.register(clientCode);
        Secrets.register(pin);
        Secrets.register(totpSecret);
    }

    /** Thrown with the names of the missing variables, never their values. */
    public static final class Missing extends IllegalStateException {
        Missing(String message) {
            super(message);
        }
    }

    /** Reads the four variables, for example with System::getenv. Throws Missing when any is empty. */
    public static AngelCredentials from(Function<String, String> env) {
        List<String> missing = new ArrayList<>();
        String[] v = new String[NAMES.size()];
        for (int i = 0; i < v.length; i++) {
            String value = env.apply(NAMES.get(i));
            v[i] = value == null ? null : value.trim();
            if (v[i] == null || v[i].isEmpty()) {
                missing.add(NAMES.get(i));
            }
        }
        if (!missing.isEmpty()) {
            throw new Missing("Live prices (callpilot.feed=angelone) need these environment variables, which are not set: "
                    + String.join(", ", missing) + ". In STS: Run > Run Configurations > CallPilot > Environment."
                    + " CallPilot does not fall back to simulated prices.");
        }
        return new AngelCredentials(v[0], v[1], v[2], v[3]);
    }

    String apiKey() {
        return apiKey;
    }

    String clientCode() {
        return clientCode;
    }

    String pin() {
        return pin;
    }

    String totpSecret() {
        return totpSecret;
    }

    /** For example ****34. */
    public String maskedClient() {
        return Secrets.last2(clientCode);
    }

    @Override
    public String toString() {
        return "AngelCredentials[client " + maskedClient() + "]";
    }
}
