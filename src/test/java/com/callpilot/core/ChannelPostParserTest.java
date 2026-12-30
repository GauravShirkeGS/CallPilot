package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ChannelPostParser.Result;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ChannelPostParserTest {
    private final ChannelPostParser parser = new ChannelPostParser();

    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }

    @Test
    void readsCommonStockStyles() {
        for (String s : new String[] {
                "BUY TATASTEEL ABOVE 150\nSL 146\nTGT 158 / 165",
                "BUY TATASTEEL ABOVE 150 SL 146 TGT 158/165",
                "🚀 Intraday: Buy Tatasteel above ₹150, stop loss - 146, targets: 158/165 🎯",
                "BUY TATASTEEL ABV 150 SL:146 TG158/165"}) {
            Command.Buy b = ((Result.Call) parser.parse(s)).buy();
            assertEquals("TATASTEEL", b.symbol(), s);
            assertEquals(bd("150"), b.entry(), s);
            assertTrue(b.above(), s);
            assertEquals(bd("146"), b.stopLoss(), s);
            assertEquals(java.util.List.of(bd("158"), bd("165")), b.targets(), s);
            assertNull(b.option(), s);
        }
        Result.Call at = (Result.Call) parser.parse("BUY M&M @ 3,150.50 SL 3100 TARGET 3250");
        assertEquals("M&M", at.buy().symbol());
        assertEquals(bd("3150.50"), at.buy().entry());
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
                "BUY TATASTEEL ABOVE 150 SL 156 TGT 158",
                // a target post alone, with no call waiting for it
                "TGT 70/80/100++",
                "Nifty 25000 pe Buy above 195 target 230 and loss 185"}) {
            assertInstanceOf(Result.Refused.class, parser.parse(s), s);
        }
        // The first post of a call split over several posts waits for its targets and stop loss (ChannelReader).
        for (String s : new String[] {"SENSEX 83600 PUT BUY ABOVE ₹55-60", "💹NIFTY 25600 CALL BUY ABOVE ₹100-105+"}) {
            assertInstanceOf(Result.Incomplete.class, parser.parse(s), s);
        }
    }

    @Test
    void updatesAreClaimsNeverTrades() {
        assertEquals("active", claim("Active 👍").summary());
        assertEquals(bd("144"), claim("144").price());
        assertEquals(bd("324"), claim("324📊").price());
        Claim first = claim("First tg done 👍\nBook your proffit ✅");
        assertEquals(1, first.targetsDone());
        assertTrue(first.book());
        Claim move = claim("110 to 140 ❤️❤️");
        assertEquals(bd("110"), move.from());
        assertEquals(bd("140"), move.to());
        assertTrue(claim("Sl hit ✅").slHit());
        Claim all = claim("160 to 260\nAll tg done 👍\nBook your proffit and enjoy ✅🤑");
        assertTrue(all.allTargets());
        assertEquals("160 to 260, all targets done, book profit", all.summary());
        assertEquals(2, claim("80 to 125\n2nd tg done 👍").targetsDone());
        assertEquals(bd("80"), claim("SL UPDATE 80").slUpdate());
        assertEquals("wait for active", claim("Wait for active 👍").summary());
        assertTrue(claim("30 to 75\nAll tg full hit 🎯\nCapital double ✔️✔️").allTargets());
    }

    @Test
    void otherPostsAreIgnored() {
        for (String s : new String[] {
                "Good Morning Family ⚜️💛\nJai shanvariya seth 🙏💖",
                "Account handling proffit book 🔥❤️",
                "Boom boom 💥",
                "Zero to hero trade ✅",
                "STOCKS FOR TOMORROW 🚀\n1. ZEN TECH\n2. ATHER ENERGY\nFOR INTRADAY STOCKS",
                "Sensex exit",
                ""}) {
            assertInstanceOf(Result.Ignored.class, parser.parse(s), s);
        }
    }

    private Claim claim(String text) {
        return ((Result.Update) parser.parse(text)).claim();
    }
}
