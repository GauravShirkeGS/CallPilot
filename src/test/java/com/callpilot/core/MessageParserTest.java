package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class MessageParserTest {
    private final MessageParser parser = new MessageParser();

    @Test
    void readsAFullCall() {
        Command.Buy b = (Command.Buy) parser.parse("buy m&m\nEntry: 3,150.50\nsl ₹3100\ntarget 3250\nexit step\nreason strong volume today");
        assertEquals(new Command.Buy("M&M", new BigDecimal("3150.50"), new BigDecimal("3100"), new BigDecimal("3250"),
                ExitRule.STEP, null, "strong volume today", false), b);
        CallPilotException old = org.junit.jupiter.api.Assertions.assertThrows(CallPilotException.class,
                () -> parser.parse("BUY INFY ENTRY 1500 SL 1480 TARGET 1540 EXIT HALF"));
        assertEquals("EXIT must be T1, STEP, PROTECT or LOCK.", old.getMessage());
    }

    @Test
    void readsOneLineAndShortCommands() {
        assertInstanceOf(Command.Buy.class, parser.parse("BUY INFY ENTRY 1500 SL 1480 TARGET 1540 EXIT PROTECT"));
        assertEquals(new Command.MoveStop(null, new BigDecimal("149")), parser.parse("SL 149"));
        assertEquals(new Command.Exit("INFY"), parser.parse("exit infy"));
        assertInstanceOf(Command.StopAll.class, parser.parse("stop all"));
    }

    @Test
    void refusesAnythingUnclear() {
        for (String bad : new String[] {
                "", "hello bhai", "SELL INFY", "STOP", "EXIT", "EXIT INFY NOW",
                "BUY INFY ENTRY 1500 TARGET 1540",
                "BUY INFY SL 1480 TARGET 1540",
                "BUY INFY ENTRY 1500 SL 1500 TARGET 1540",
                "BUY INFY ENTRY 1500 SL 1480 TARGET 1490",
                "BUY INFY ENTRY 1500 SL 1480 SL 1470 TARGET 1540",
                "BUY INFY ENTRY 1500-1505 SL 1480 TARGET 1540",
                "BUY INFY ENTRY 1500 SL 1480 TARGET 1540 QTY 10",
                "BUY INFY ENTRY 1500 SL -1480 TARGET 1540",
                "BUY TATA STEEL ENTRY 150 SL 146 TARGET 158",
                "BUY ENTRY 150 SL 146 TARGET 158"}) {
            assertThrows(CallPilotException.class, () -> parser.parse(bad), bad);
        }
    }
}
