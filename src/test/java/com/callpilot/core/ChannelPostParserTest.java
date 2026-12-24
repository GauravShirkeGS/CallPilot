package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.callpilot.core.ChannelPostParser.Result;
import java.math.BigDecimal;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ChannelPostParserTest {
    private final ChannelPostParser parser = new ChannelPostParser();

    private Result parse(String text) {
        return parser.parse(text, Set.of("TATASTEEL"));
    }

    @Test
    void readsCommonStyles() {
        Command.Buy expected = new Command.Buy("TATASTEEL", new BigDecimal("150"), new BigDecimal("146"),
                new BigDecimal("158"), null, null, null, true);
        for (String s : new String[] {
                "BUY TATASTEEL ABOVE 150\nSL 146\nTGT 158 / 165",
                "BUY TATASTEEL ABOVE 150 SL 146 TGT 158/165",
                "🚀 Intraday: Buy Tatasteel above ₹150, stop loss - 146, targets: 158/165/170 🎯",
                "BUY TATASTEEL ABV 150 SL:146 TGT158"}) {
            assertEquals(new Result.Call(expected), parse(s), s);
        }
        Result.Call at = (Result.Call) parse("BUY M&M @ 3,150.50 SL 3100 TARGET 3250");
        assertEquals("M&M", at.buy().symbol());
        assertEquals(new BigDecimal("3150.50"), at.buy().entry());
        assertEquals(false, at.buy().above());
    }

    @Test
    void refusesUnclearCalls() {
        for (String s : new String[] {
                "BUY NIFTY 24500 FUT ABOVE 120 SL 100 TGT 150",
                "BUY NIFTY ABOVE 24500 SL 24400 TGT 24700",
                "BUY TATASTEEL ABOVE 150 TGT 158",
                "BUY TATASTEEL ABOVE 150-152 SL 146 TGT 158",
                "DON'T BUY TATASTEEL ABOVE 150 SL 146 TGT 158",
                "BUY TATASTEEL ABOVE 150 SL 146 TGT 158 IF NIFTY ABOVE 24500",
                "BUY TATASTEEL ABOVE 150 SL 146 TGT 158 BUY SBIN ABOVE 800 SL 790 TGT 820",
                "BUY TATA STEEL ABOVE 150 SL 146 TGT 158",
                "BUY TATASTEEL ABOVE 150 SL 156 TGT 158"}) {
            assertInstanceOf(Result.Refused.class, parse(s), s);
        }
    }

    @Test
    void readsUpdates() {
        assertEquals(new Result.BookHalf("TATASTEEL"), parse("TATASTEEL 158 done, book half profit"));
        assertEquals(new Result.ExitAll("TATASTEEL"), parse("Exit Tatasteel"));
        assertEquals(new Result.Mention("TATASTEEL"), parse("Don't exit TATASTEEL"));
        assertEquals(new Result.Mention("TATASTEEL"), parse("Will book half TATASTEEL at 160"));
        assertInstanceOf(Result.Ignored.class, parse("SBIN target done, book half"));
        assertInstanceOf(Result.Ignored.class, parse("Good morning traders, market looks positive today"));
    }
}
