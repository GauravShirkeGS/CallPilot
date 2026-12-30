package com.callpilot.app.angel;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** The published test values of RFC 6238 (appendix B, SHA-1). */
class TotpTest {
    private static final byte[] KEY = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void matchesTheRfcTestValues() {
        assertEquals("94287082", Totp.code(KEY, 59, 8));
        assertEquals("07081804", Totp.code(KEY, 1111111109, 8));
        assertEquals("14050471", Totp.code(KEY, 1111111111, 8));
        assertEquals("89005924", Totp.code(KEY, 1234567890, 8));
        assertEquals("69279037", Totp.code(KEY, 2000000000, 8));
        assertEquals("65353130", Totp.code(KEY, 20000000000L, 8));
    }

    @Test
    void sixDigitsFromABase32Secret() {
        assertArrayEquals(KEY, Totp.base32("GEZD GNBV GY3T QOJQ GEZD GNBV GY3T QOJQ"));
        assertEquals("287082", Totp.code("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", 59));
        assertEquals("081804", Totp.code("gezdgnbvgy3tqojqgezdgnbvgy3tqojq", 1111111109));
    }

    @Test
    void waitsForTheNextCode() {
        assertEquals(30, Totp.secondsToNextStep(60));
        assertEquals(1, Totp.secondsToNextStep(89));
    }

    @Test
    void aBadSecretIsRefusedWithoutShowingIt() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Totp.code("NOT-BASE32-189!", 59));
        assertFalse(e.getMessage().contains("189"));
    }
}
