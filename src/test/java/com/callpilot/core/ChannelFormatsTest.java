package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ChannelPostParser.Result;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The channel's real posts (24 Dec 2026), exactly as posted. */
class ChannelFormatsTest {
    static final String POST_1 = "Sensex 82700 pe\nBuy - 160 ++\nTg - 180 / 200 ++\nSl 100";
    static final String POST_2 = "Sensex 82500 pe\nBuy - 125 ++\nTg 150 / 180 / 200 ++\nSl 90";
    static final String POST_3 = "Sensex 82400 pe\nBuy - 170 - 180++\nTg - 220 / 250 ++\nSl 120\nRisky trade use low quantity";
    static final String POST_4 = "🚩COMMODITY LOVERS💝💝\n☄️ CRUDEOIL 7600PE☄️\nAbove🔼 -  320\nTRG🎯 - 350/365/390+\nSL🚫- 260\nEX - JAN";

    private final ChannelPostParser parser = new ChannelPostParser();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private Command.Buy call(String text) {
        Result r = parser.parse(text);
        assertInstanceOf(Result.Call.class, r, () -> text + " -> " + r);
        return ((Result.Call) r).buy();
    }

    @Test
    void post1() {
        Command.Buy b = call(POST_1);
        assertEquals("SENSEX 82700 PE", b.option().label());
        assertFalse(b.option().hasExpiry());
        assertEquals(bd("160"), b.entry());
        assertTrue(b.above());
        assertNull(b.entryHigh());
        assertEquals(bd("100"), b.stopLoss());
        assertEquals(List.of(bd("180"), bd("200")), b.targets());
        assertEquals(bd("180"), b.target());
        assertEquals(Tag.NORMAL, b.tag());
    }

    @Test
    void post2() {
        Command.Buy b = call(POST_2);
        assertEquals("SENSEX 82500 PE", b.option().label());
        assertEquals(bd("125"), b.entry());
        assertTrue(b.above());
        assertEquals(bd("90"), b.stopLoss());
        assertEquals(List.of(bd("150"), bd("180"), bd("200")), b.targets());
        assertEquals(Tag.NORMAL, b.tag());
    }

    @Test
    void post3IsARiskyRange() {
        Command.Buy b = call(POST_3);
        assertEquals("SENSEX 82400 PE", b.option().label());
        assertEquals(bd("170"), b.entry());
        assertEquals(bd("180"), b.entryHigh());
        assertFalse(b.above());
        assertEquals(bd("120"), b.stopLoss());
        assertEquals(List.of(bd("220"), bd("250")), b.targets());
        assertEquals(Tag.RISKY, b.tag());
    }

    @Test
    void post4IsACommodity() {
        Result r = parser.parse(POST_4);
        Result.Refused refused = assertInstanceOf(Result.Refused.class, r);
        assertTrue(refused.why().contains("CRUDEOIL is a commodity"), refused.why());
        assertEquals("CRUDEOIL 7600 PE", refused.understood());
        assertInstanceOf(Result.Refused.class, parser.parse(
                "Crudeoil 7650 pe\nEx 15 JN\nBuy - 320++\nTg - 340 / 360 / 380+++\nSl - 280"));
    }

    @Test
    void acceptsBuyOrAboveAndEveryTargetWord() {
        for (String word : new String[] {"TG", "TGT", "TRG", "TARGET", "Tg", "trg", "target"}) {
            Command.Buy b = call("NIFTY 26000 CE\nBuy 100\n" + word + " - 110 / 120\nSL 90");
            assertEquals(List.of(bd("110"), bd("120")), b.targets(), word);
        }
        Command.Buy above = call("NIFTY 26000 CE\nAbove - 100\nTRG - 110/120+\nSL - 90");
        assertTrue(above.above());
        assertEquals(bd("100"), above.entry());
        Command.Buy joined = call("☄️ NIFTY 26000CE☄️ 🔥\nBUY 100++\nTG 110\nSL 90");
        assertEquals("NIFTY 26000 CE", joined.option().label());
        assertTrue(joined.above());
    }

    @Test
    void plusOnlyAfterTheEntryOrATarget() {
        assertInstanceOf(Result.Refused.class, parser.parse("NIFTY 26000 CE\nBuy 100\nTG 110\nSL 90 ++"));
        assertInstanceOf(Result.Refused.class, parser.parse("NIFTY 26000 CE ++\nBuy 100\nTG 110\nSL 90"));
        assertFalse(call("NIFTY 26000 CE\nBuy 100\nTG 110 ++\nSL 90").above());
    }

    @Test
    void readsTheExpiryWherever() {
        Command.OptionSpec day = call("Sensex 82700 pe\nEx 15 JN\nBuy - 160 ++\nTg - 180\nSl 100").option();
        assertEquals(15, day.expiryDay());
        assertEquals(1, day.expiryMonth());
        Command.OptionSpec month = call("Sensex 82700 pe\nBuy - 160 ++\nTg - 180\nSl 100\nEX - JAN").option();
        assertTrue(month.isMonthly());
        assertEquals(1, month.expiryMonth());
        assertEquals("JAN monthly", month.expiryText());
    }

    @Test
    void tags() {
        assertEquals(Tag.RISKY, Tag.of("Risky trade use low quantity"));
        assertEquals(Tag.RISKY, Tag.of("HIGH RISK"));
        assertEquals(Tag.RISKY, Tag.of("use low quantity"));
        for (String btst : new String[] {"BTST", "stbt", "Overnight", "carry", "POSITIONAL", "BTST risky trade"}) {
            assertEquals(Tag.BTST, Tag.of(btst), btst);
        }
        assertEquals(Tag.NORMAL, Tag.of(POST_1));
        assertEquals(Tag.BTST, call("Sensex 82700 pe\nBuy - 160 ++\nTg - 180\nSl 100\nBTST risky trade").tag());
        assertEquals(Tag.RISKY, call("Sensex 82700 pe\nBuy 160\nTg 180\nSl 100\nHigh risk trade").tag());
    }

    @Test
    void monthlyExpiryIsTheLastOfThatMonthAndNeverReplaced() {
        ContractList list = new ContractList(SampleContracts.TODAY, List.of(
                c("2026-12-31", "1"), c("2027-01-07", "2"), c("2027-01-14", "3"), c("2027-01-28", "4"), c("2027-02-25", "5")));
        Command.OptionSpec jan = new Command.OptionSpec("SENSEX", bd("82700"), OptionType.PE, null, 1, null);
        assertEquals(LocalDate.of(2027, 1, 28), list.find(jan, SampleContracts.TODAY).expiry());
        Command.OptionSpec jan15 = new Command.OptionSpec("SENSEX", bd("82700"), OptionType.PE, 15, 1, null);
        String why = org.junit.jupiter.api.Assertions.assertThrows(CallPilotException.class,
                () -> list.find(jan15, SampleContracts.TODAY)).getMessage();
        assertTrue(why.contains("no expiry on 15 JAN"), why);
        Command.OptionSpec mar = new Command.OptionSpec("SENSEX", bd("82700"), OptionType.PE, null, 3, null);
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(CallPilotException.class,
                () -> list.find(mar, SampleContracts.TODAY)).getMessage().contains("no expiry in MAR"));
        Command.OptionSpec none = new Command.OptionSpec("SENSEX", bd("82700"), OptionType.PE, null, null, null);
        assertEquals(LocalDate.of(2026, 12, 31), list.find(none, LocalDate.of(2026, 12, 31)).expiry(), "today counts");
    }

    private static Contract c(String expiry, String token) {
        return new Contract("SENSEX", bd("82700"), OptionType.PE, LocalDate.parse(expiry), 20, "BFO", token, "S" + token);
    }
}
