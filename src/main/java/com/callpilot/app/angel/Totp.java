package com.callpilot.app.angel;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Time-based one-time codes as in RFC 6238: HMAC-SHA1, 30-second steps, 6 digits. The secret is Base32. */
public final class Totp {
    public static final int STEP_SECONDS = 30;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private Totp() {
    }

    public static String code(String base32Secret, long epochSeconds) {
        return code(base32(base32Secret), epochSeconds, 6);
    }

    static String code(byte[] key, long epochSeconds, int digits) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(Math.floorDiv(epochSeconds, STEP_SECONDS)).array());
            int offset = h[h.length - 1] & 0x0f;
            int binary = ((h[offset] & 0x7f) << 24) | ((h[offset + 1] & 0xff) << 16)
                    | ((h[offset + 2] & 0xff) << 8) | (h[offset + 3] & 0xff);
            int code = binary % (int) Math.pow(10, digits);
            return String.format(Locale.ROOT, "%0" + digits + "d", code);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA1 is not available", e);
        }
    }

    /** Seconds until the next code, so a second try can wait for a new one. */
    public static long secondsToNextStep(long epochSeconds) {
        return STEP_SECONDS - Math.floorMod(epochSeconds, STEP_SECONDS);
    }

    /** Decodes Base32 (RFC 4648). Spaces, dashes and padding are ignored. The value never appears in the error. */
    static byte[] base32(String text) {
        String s = text.toUpperCase(Locale.ROOT).replaceAll("[\\s=-]", "");
        if (s.isEmpty()) {
            throw new IllegalArgumentException("ANGEL_TOTP_SECRET is empty");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int buffer = 0, bits = 0;
        for (char c : s.toCharArray()) {
            int v = ALPHABET.indexOf(c);
            if (v < 0) {
                throw new IllegalArgumentException("ANGEL_TOTP_SECRET is not a valid Base32 secret");
            }
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out.write((buffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }
}
