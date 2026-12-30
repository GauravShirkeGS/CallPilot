package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.callpilot.core.PostLogView;
import org.junit.jupiter.api.Test;

/** The two missed calls of 30 Dec 2026 are read exactly as the reader reads them live. */
class CallPilotCandlesTest {
    @Test
    void theTwoMissedCallsAreUnderstood() {
        assertEquals("SENSEX 82400 CE, nearest expiry · buy 470 ++ (at or above) · SL 435 · targets 490 / 530 / 570",
                PostLogView.describe(CallPilotCandles.read(CallPilotCandles.MISSED.get(0))));
        assertEquals("SENSEX 82600 CE, nearest expiry · buy 420 ++ (at or above) · SL 380 · targets 450 / 470",
                PostLogView.describe(CallPilotCandles.read(CallPilotCandles.MISSED.get(1))));
    }
}
