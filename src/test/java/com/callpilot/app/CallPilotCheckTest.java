package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.callpilot.core.Command;
import com.callpilot.core.OptionType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The contract words given to the read-only check. Unclear input is refused, never guessed. */
class CallPilotCheckTest {
    private static Command.OptionSpec spec(String text) {
        return CallPilotCheck.optionSpec(List.of(text.split(" ")));
    }

    @Test
    void readsAnOptionWithOrWithoutADate() {
        assertEquals(new Command.OptionSpec("SENSEX", new BigDecimal("82000"), OptionType.CE, null, null, null),
                spec("sensex 82000 ce"));
        assertEquals(new Command.OptionSpec("NIFTY", new BigDecimal("26000"), OptionType.PE, 29, 12, null),
                spec("NIFTY 26000 PE 29 DEC"));
        assertEquals(new Command.OptionSpec("NIFTY", new BigDecimal("26000"), OptionType.PE, 5, 1, 2027),
                spec("NIFTY 26000 PE 05-01-2027"));
    }

    @Test
    void refusesWhatIsNotClearlyAnOption() {
        assertNull(spec("TATASTEEL"));
        assertNull(spec("NIFTY 26000 FUT"));
        assertNull(spec("NIFTY ABC CE"));
        assertNull(spec("NIFTY 26000 CE 32 DEC"));
        assertNull(spec("NIFTY 26000 CE 29 DECEMBERISH"));
        assertNull(spec("NIFTY 26000 CE NEXT WEEK PLEASE"));
    }
}
