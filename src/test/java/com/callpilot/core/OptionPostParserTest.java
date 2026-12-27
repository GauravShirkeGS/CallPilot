package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ChannelPostParser.Result;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class OptionPostParserTest {
    private final OptionPostParser parser = new OptionPostParser();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    private static Command.OptionSpec spec(String name, String strike, OptionType type) {
        return new Command.OptionSpec(name, bd(strike), type, null, null, null);
    }

    private static Command.Buy buy(Command.OptionSpec spec, String entry, String sl, String target, boolean above) {
        return new Command.Buy(spec.label(), bd(entry), bd(sl), bd(target), null, null, null, above, spec);
    }

    @Test
    void readsTheChannelExampleInEveryLayout() {
        Command.Buy expected = buy(spec("SENSEX", "82000", OptionType.CE), "420", "380", "500", false);
        for (String s : new String[] {
                "Sensex 82000 ce\nBuy 420\nTgt 500\nSl 380",
                "SENSEX 82000 CE BUY 420 TGT 500 SL 380",
                "\n\nsEnSeX 82000 Ce\n\n  buy 420 \n\n tgt 500\n sl 380\n",
                "BUY SENSEX 82000 CE AT 420 SL 380 TARGET 500",
                "SENSEX82000CE BUY420 SL380 TGT500",
                "Sensex 82,000 CE 🚀 buy ₹420, stop loss 380, target 500"}) {
            assertEquals(expected, parser.parse(s), s);
        }
    }

    @Test
    void readsAboveBuyLastAndSeveralTargets() {
        Command.OptionSpec s = spec("SENSEX", "82000", OptionType.CE);
        assertEquals(new Command.Buy(s.label(), bd("420"), bd("380"), bd("500"), null, null, null, true, s, null,
                List.of(bd("500"), bd("550"), bd("600")), Tag.NORMAL),
                parser.parse("BUY SENSEX 82000 CE ABOVE 420 SL 380 TGT 500/550/600"));
        assertEquals(List.of(bd("500"), bd("550")),
                parser.parse("Sensex 82000 CE\nAbove 420\nSL 380\nTargets 500 / 550\nBuy").targets());
    }

    @Test
    void readsPutsStockOptionsAndBankNifty() {
        assertEquals(buy(spec("NIFTY", "26000", OptionType.PE), "40", "37", "50", false),
                parser.parse("NIFTY 26000 PE BUY 40 SL 37 TGT 50"));
        assertEquals("BANKNIFTY", parser.parse("Bank Nifty 58000 PE buy 300 sl 270 tgt 360").option().underlying());
        assertEquals("RELIANCE 1400 CE", parser.parse("RELIANCE 1400 CE BUY 25.50 SL 20 TGT 35").option().label());
    }

    @Test
    void readsAnExpiryDateAfterTheType() {
        Command.OptionSpec noYear = parser.parse("SENSEX 82000 CE 7 JAN BUY 420 SL 380 TGT 500").option();
        assertEquals(7, noYear.expiryDay());
        assertEquals(1, noYear.expiryMonth());
        assertNull(noYear.expiryYear());
        Command.OptionSpec dashed = parser.parse("NIFTY 26000 CE 29-12-2026 BUY 100 SL 80 TGT 140").option();
        assertEquals(29, dashed.expiryDay());
        assertEquals(12, dashed.expiryMonth());
        assertEquals(2026, dashed.expiryYear());
        assertEquals(2026, parser.parse("NIFTY 26000 CE expiry 29DEC26 BUY 100 SL 80 TGT 140").option().expiryYear());
        assertNull(parser.parse("NIFTY 26000 CE BUY 100 SL 80 TGT 140").option().expiryDay());
    }

    @Test
    void refusesUnclearPosts() {
        for (String s : new String[] {
                "SENSEX 82000 CE 82500 CE BUY 420 SL 380 TGT 500",
                "SENSEX 82000 CE 82000 PE BUY 420 SL 380 TGT 500",
                "SELL SENSEX 82000 CE AT 420 SL 460 TGT 350",
                "SENSEX 82000 CE BUY 420 SL 380 TGT 500 WRITE",
                "NIFTY 26000 CE FUT BUY 100 SL 80 TGT 140",
                "SENSEX 82000 CE BUY 420 TGT 500",
                "SENSEX 82000 CE BUY 420 SL 380",
                "SENSEX 82000 CE SL 380 TGT 500",
                "SENSEX 82000 CE BUY 420 SL 450 TGT 500",
                "SENSEX 82000 CE BUY 420 SL 380 TGT 400",
                "SENSEX 82000 CE BUY 420 SL 380 SL 370 TGT 500",
                "SENSEX 82000 CE BUY 420 SL 380 TGT 500 HERO",
                "SENSEX 82000 CE BUY 420 SL 380 TGT 500 IF SENSEX ABOVE 82100",
                "SENSEX 82000 CE 32 DEC BUY 420 SL 380 TGT 500",
                "SENSEX 82000 CE 31 FEB BUY 420 SL 380 TGT 500",
                "SENSEX 82000 CE EXPIRY NEXT BUY 420 SL 380 TGT 500",
                "SENSEX 82000 CALL BUY 420 SL 380 TGT 500",
                "SENSEX 82000 CE BUY 420 SL 380 TGT 500 2 LOTS",
                "SENSEX 82000 CE 420 SL 380 TGT 500 BUY",
                "BUY SENSEX 82000 CE BUY 420 SL 380 TGT 500",
                "SENSEX 82000 CE BUY 425-420 SL 380 TGT 500",
                "SENSEX 82000 CE BUY 420 SL 380 TGT 500 / 450",
                "SENSEX 82000 CE BUY 420 SL 380 + TGT 500",
                "SENSEX 82000 CE BUY 420 SL 380 TGT 500 EX NEXT",
                "SENSEX 82000 CE 7 JAN BUY 420 SL 380 TGT 500 EX 14 JAN",
                "SENSEX CE BUY 420 SL 380 TGT 500",
                "82000 CE BUY 420 SL 380 TGT 500",
                "BUY 82000 CE AT 420 SL 380 TGT 500"}) {
            assertThrows(CallPilotException.class, () -> parser.parse(s), s);
        }
    }

    @Test
    void channelPostsAreRoutedAndRefusedWithAReason() {
        ChannelPostParser channel = new ChannelPostParser();
        Result call = channel.parse("Sensex 82000 ce\nBuy 420\nTgt 500\nSl 380");
        assertEquals("SENSEX", ((Result.Call) call).buy().option().underlying());
        Result refused = channel.parse("Sensex 82000 ce\nBuy 420\nTgt 500");
        assertTrue(((Result.Refused) refused).why().contains("stop loss"));
        // Exit and book-half posts from the channel are never traded any more.
        assertInstanceOf(Result.Ignored.class, channel.parse("Sensex exit"));
        assertInstanceOf(Result.Ignored.class, channel.parse("EXIT SENSEX"));
        assertInstanceOf(Result.Refused.class, channel.parse("Sensex 82000 ce exit"));
    }

    @Test
    void botCommandsNameAnOption() {
        MessageParser bot = new MessageParser();
        assertEquals(new Command.Exit("SENSEX 82000 CE"), bot.parse("exit sensex 82000 ce"));
        assertEquals(new Command.Exit("SENSEX"), bot.parse("EXIT SENSEX"));
        assertEquals(new Command.SellHalf("NIFTY 26000 PE"), bot.parse("HALF NIFTY 26000 PE"));
        assertEquals(new Command.MoveStop("SENSEX 82000 CE", bd("400")), bot.parse("SL SENSEX 82000 CE 400"));
        assertEquals(new Command.SetPrice("SENSEX", bd("450")), bot.parse("PRICE SENSEX 450"));
        assertEquals(new Command.SetPrice("SENSEX 82000 CE", bd("450")), bot.parse("PRICE SENSEX 82000 CE 450"));
        Command.Buy b = (Command.Buy) bot.parse("BUY SENSEX 82000 CE ABOVE 420 SL 380 TARGET 500");
        assertEquals("SENSEX 82000 CE", b.option().label());
        assertTrue(assertThrows(CallPilotException.class, () -> bot.parse("BUY SENSEX 82000 CE ABOVE 420 TARGET 500"))
                .getMessage().contains("stop loss"));
    }
}
