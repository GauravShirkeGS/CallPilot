package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ContractListTest {
    private final ContractList list = SampleContracts.list();
    private final LocalDate today = SampleContracts.TODAY;

    private static Command.OptionSpec spec(String name, String strike, OptionType type, Integer d, Integer m, Integer y) {
        return new Command.OptionSpec(name, new BigDecimal(strike), type, d, m, y);
    }

    private String refusal(Command.OptionSpec spec, LocalDate day) {
        return assertThrows(CallPilotException.class, () -> list.find(spec, day)).getMessage();
    }

    @Test
    void noDateMeansTheNearestExpiryThatHasNotPassed() {
        Contract c = list.find(spec("SENSEX", "82000", OptionType.CE, null, null, null), today);
        assertEquals(LocalDate.of(2026, 12, 31), c.expiry());
        assertEquals(20, c.lotSize());
        assertEquals("BFO", c.exchange());
        assertEquals("1001", c.token());
        assertEquals(LocalDate.of(2026, 12, 29),
                list.find(spec("NIFTY", "26000", OptionType.PE, null, null, null), today).expiry());
        assertEquals("NFO", list.find(spec("NIFTY", "26000", OptionType.PE, null, null, null), today).exchange());
    }

    @Test
    void aGivenDateIsUsedWithTheLotSizeOfThatExpiry() {
        Contract jan = list.find(spec("SENSEX", "82000", OptionType.CE, 7, 1, null), today);
        assertEquals(LocalDate.of(2027, 1, 7), jan.expiry());
        assertEquals(25, jan.lotSize());
        assertEquals(LocalDate.of(2026, 12, 31),
                list.find(spec("SENSEX", "82000", OptionType.CE, 31, 12, 2026), today).expiry());
    }

    @Test
    void refusesWhenThereIsNoExactContract() {
        String wrongDate = refusal(spec("SENSEX", "82000", OptionType.CE, 30, 12, null), today);
        assertTrue(wrongDate.contains("no expiry on 30 DEC") && wrongDate.contains("31 DEC 2026"), wrongDate);
        assertTrue(refusal(spec("SENSEX", "82000", OptionType.CE, 24, 12, 2026), today).contains("no expiry on 24 DEC 2026"));
        assertTrue(refusal(spec("SENSEX", "82050", OptionType.CE, null, null, null), today).contains("no SENSEX 82050 CE"));
        assertTrue(refusal(spec("BANKEX", "60000", OptionType.CE, null, null, null), today).contains("no BANKEX options"));
        assertTrue(refusal(spec("SENSEX", "82000", OptionType.PE, null, null, null), LocalDate.of(2027, 1, 1))
                .contains("not expired"));
    }

    @Test
    void strikeMatchesWhateverTheScale() {
        assertEquals("1001", list.find(spec("SENSEX", "82000.00", OptionType.CE, null, null, null), today).token());
    }
}
