package com.callpilot.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.callpilot.core.Contract;
import com.callpilot.core.OptionType;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScripMasterTest {
    /** The first two rows are real rows from Angel One's file of 24 Dec 2026. */
    private static final String FILE = """
            [{"token":"35235","symbol":"NIFTY29DEC2630000CE","name":"NIFTY","expiry":"29DEC2026","strike":"3000000.000000","lotsize":"65","instrumenttype":"OPTIDX","exch_seg":"NFO","tick_size":"5.000000","freeze_qty":"1801","is_cas_enabled":false},
             {"token":"1124805","symbol":"SENSEX27MAR82000PE","name":"SENSEX","expiry":"25MAR2027","strike":"8200000.000000","lotsize":"25","instrumenttype":"OPTIDX","exch_seg":"BFO","tick_size":"5.000000"},
             {"token":"35001","symbol":"NIFTY29DEC26FUT","name":"NIFTY","expiry":"29DEC2026","strike":"-1.000000","lotsize":"65","instrumenttype":"FUTIDX","exch_seg":"NFO","tick_size":"10.000000"},
             {"token":"3045","symbol":"SBIN-EQ","name":"SBIN","expiry":"","strike":"-1.000000","lotsize":"1","instrumenttype":"","exch_seg":"NSE","tick_size":"5.000000"},
             {"token":"9","symbol":"NIFTY29DEC26BADCE","name":"NIFTY","expiry":"29DEC2026","strike":"abc","lotsize":"65","instrumenttype":"OPTIDX","exch_seg":"NFO"},
             {"token":"8","symbol":"MCXOPT","name":"GOLD","expiry":"29DEC2026","strike":"100.000000","lotsize":"1","instrumenttype":"OPTFUT","exch_seg":"MCX"}]
            """;

    @Test
    void keepsOnlyOptionsAndDividesTheStrikeBy100() throws Exception {
        List<Contract> contracts = ScripMaster.read(new ByteArrayInputStream(FILE.getBytes(StandardCharsets.UTF_8)));
        assertEquals(2, contracts.size());
        assertEquals(new Contract("NIFTY", new BigDecimal("30000"), OptionType.CE, LocalDate.of(2026, 12, 29), 65,
                "NFO", "35235", "NIFTY29DEC2630000CE"), contracts.get(0));
        Contract sensex = contracts.get(1);
        assertEquals(0, new BigDecimal("82000").compareTo(sensex.strike()));
        assertEquals(OptionType.PE, sensex.type());
        assertEquals(LocalDate.of(2027, 3, 25), sensex.expiry());
        assertEquals(25, sensex.lotSize());
        assertEquals("BFO", sensex.exchange());
    }
}
