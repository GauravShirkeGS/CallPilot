package com.callpilot.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.callpilot.core.ChannelPostParser.Result;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The reader (owner, 30 Dec 2026): words are flexible, numbers never. Today's two refused calls, 30 misspelled
 * versions of one call, and 30 ordinary posts that must never become calls.
 */
class ReaderTest {
    private static final String TODAY_12332 = "Sensex - 82600 ce\n\nBuy - 420 ++\n\nTg 450 470 ++\n\nSl 380";
    private static final String EXPECTED = "SENSEX 82600 CE, nearest expiry · buy 420 ++ (at or above) · SL 380 · targets 450 / 470";

    private final ChannelPostParser parser = new ChannelPostParser();

    @AfterEach
    void defaultWords() {
        ReaderWords.use(null);
    }

    private String read(String text) {
        Result r = parser.parse(text);
        if (r instanceof Result.Call c) {
            return PostLog.describe(c.buy());
        }
        return r instanceof Result.Refused f ? "refused: " + f.why() : r.getClass().getSimpleName();
    }

    // ---- Today's two refused calls -------------------------------------------------------------------

    @Test
    void todays0933CallWithADashAfterTheName() {
        assertEquals(EXPECTED, read(TODAY_12332));
    }

    @Test
    void todays0919SplitCallAllThreePostsInTheSameSecond() {
        Instant at = Instant.parse("2026-12-30T03:49:08Z");
        ChannelReader reader = new ChannelReader();
        List<ChannelReader.Out> outs = new ArrayList<>();
        // As loaded from the database: none of them is a reply.
        outs.addAll(reader.onPost(new ChannelPost(1919, -100, 12320, null, "NEW", "📊 SENSEX 82400 CALL BUY ABOVE ₹470+", at)));
        outs.addAll(reader.onPost(new ChannelPost(1920, -100, 12321, null, "NEW", "TGT 490/530/570++", at)));
        outs.addAll(reader.onPost(new ChannelPost(1921, -100, 12322, null, "NEW", "SL 435", at)));
        assertInstanceOf(ChannelReader.Out.Waiting.class, outs.get(0));
        assertEquals(0, ((ChannelReader.Out.Part) outs.get(1)).seconds());
        ChannelReader.Out.Joined j = (ChannelReader.Out.Joined) outs.get(3);
        assertEquals("SENSEX 82400 CE, nearest expiry · buy 470 ++ (at or above) · SL 435 · targets 490 / 530 / 570",
                PostLog.describe(j.buy()));
        assertEquals(3, j.posts());
        assertFalse(reader.waiting());
    }

    // ---- A. Symbols and spelling ----------------------------------------------------------------------

    @Test
    void thirtyMisspelledAndDifferentlyWrittenVersionsReadTheSame() {
        String[] posts = {
                TODAY_12332,
                "SENSEX-82600CE Buy 420++ Tg 450/470++ SL 380",
                "Sensex 82600 ce Buy 420 ++ Tg 450 470 ++ Sl 380",
                "sensx 82600 ce buy 420 ++ tg 450 470 ++ sl 380",
                "SENSXE 82600 CE BUY 420 ++ TG 450 470 ++ SL 380",
                "SENSEZ 82600 CE BUY 420 ++ TG 450 470 ++ SL 380",
                "Sensex 82600 call buy 420++ target 450/470 stoploss 380",
                "Sensex 82600 ce by 420 ++ tgt 450 470 sl 380",
                "Sensex 82600 ce abv 420 tg 450 470 sl 380",
                "Sensex 82600 ce above 420 trg 450 470 s.l 380",
                "Sensex 82600 ce entry 420 ++ trgt 450/470 s/l 380",
                "Sensex 82600 ce @ 420 ++ tp 450 470 💀 380",
                "Sensex 82600 ce buy 420 ++ 🎯 450 / 470 🚫 380",
                "Sensex 82600 ce buy 420 ++ traget 450 470 stop loss 380",
                "Sensex 82600 ce buy 420 ++ tagret 450 470 sl 380",
                "Sensex 82600 ce buy 420 ++ targt 450 470 sl 380",
                "Sensex 82600 ce buy 420 ++ tarket 450 470 sl 380",
                "Sensex 82600 ce aboev 420 tg 450 470 sl 380",
                "Sensex 82600 ce abve 420 tg 450 470 sl 380",
                "Sensex 82600 ce buy 420 ++ tg 450 470 stoplos 380",
                "Sensex 82600 ce buy 420 ++ tg 450 470 stpoloss 380",
                "• Sensex | 82600 | ce\n• Buy = 420 ++\n• Tg : 450 / 470 ++\n• Sl = 380",
                "SENSEX 82600 CE\nBUY: 420++\nTG: 450/470++\nSL: 380",
                "sensex 82600ce buy420++ tg450/470++ sl380",
                "Sensex 82600 Ce 🚀\nBuy - 420 ++ 🔥\nTg - 450 / 470 ++ 🎯\nSl - 380 ❌",
                "Sensex 82600 ce\nBuy — 420 ++\nTg – 450 / 470 ++\nSl – 380",
                "SENSEX 82600 CE BUY 420 ++ TARGETS 450/470 SL 380",
                "Sensex 82600 call\nBy - 420 ++\nTrgt 450 470 ++\nS.L 380",
                "Sl.380 Sensex 82600 ce Buy.420 ++ Tg.450 470",
                "SeNsEx 82600 cE bUy 420 ++ tG 450 / 470 sL 380"};
        assertEquals(30, posts.length);
        for (String p : posts) {
            assertEquals(EXPECTED, read(p), p);
        }
    }

    @Test
    void indexNamesAreCorrectedButNeverMixedUp() {
        assertEquals("NIFTY", ReaderWords.current().canonical("NIFTI"));
        assertEquals("BANKNIFTY", ReaderWords.current().canonical("BANKNIFT"));
        assertEquals("FINNIFTY", ReaderWords.current().canonical("FINIFTY"));
        assertEquals("MIDCPNIFTY", ReaderWords.current().canonical("MIDCPNIFY"));
        for (String name : ReaderWords.INDEXES) {
            assertEquals(name, ReaderWords.current().canonical(name));
        }
        // NIFTY is never read as another index, and the others never as NIFTY.
        assertNull(ReaderWords.current().canonical("NIFTYY")); // an extra letter is not allowed
        assertEquals("NIFTY 25250 PE, nearest expiry · buy 65 ++ (at or above) · SL 50 · targets 75 / 90",
                read("Nifti 25250 pe\nBuy - 65 ++\nTg - 75 / 90 ++\nSl 50"));
        assertTrue(read("Banknifty 62800 pe buy 130 tg 150 sl 110").startsWith("BANKNIFTY 62800 PE"));
        assertTrue(read("Finifty 26000 pe buy 30 tg 40 sl 20").startsWith("FINNIFTY 26000 PE"));
    }

    @Test
    void cePeCallAndPutMustBeExact() {
        for (String p : new String[] {
                "Sensex 82600 cee buy 420 tg 450 sl 380",
                "Sensex 82600 pee buy 420 tg 450 sl 380",
                "Sensex 82600 cal buy 420 tg 450 sl 380",
                "Sensex 82600 pt buy 420 tg 450 sl 380"}) {
            assertFalse(parser.parse(p) instanceof Result.Call, p);
        }
        assertTrue(read("Sensex 82600 put buy 420 tg 450 sl 380").startsWith("SENSEX 82600 PE"));
    }

    @Test
    void numbersAreNeverGuessed() {
        for (String p : new String[] {
                "Sensex 82600 ce buy 420 tg 450 sl 380 500",           // a number without a word
                "Sensex 82600 ce buy 42O tg 450 sl 380",               // the letter O in a number
                "Sensex 82600 ce buy 420 tg 450,470 sl 380",           // a comma between numbers
                "Sensex 82600 ce buy 420 tg 450 - 470 sl 380",         // a dash between numbers is only a range after Buy
                "Sensex 82600 ce buy 420 tg 450.470 sl 380",           // not a clear number
                "Sensex 82600 ce buy 420 tg 400 sl 380",               // target 1 not above the entry
                "Sensex 82600 ce buy 420 tg 450 sl 430",               // stop loss not below the entry
                "Sensex 82600 ce buy 420 tg 470 450 sl 380",           // targets do not rise
                "Sensex 82600 ce buy 420-410 tg 470 sl 380"}) {        // a short range in one post
            assertInstanceOf(Result.Refused.class, parser.parse(p), p);
        }
        assertEquals("SENSEX 82600 CE, nearest expiry · buy 190 to 200 · SL 160 · targets 230 / 250 / 270",
                read("Sensex 82600 ce\nBuy - 190 - 200 ++\nTg - 230 / 250 / 270 ++\nSl - 160"));
    }

    @Test
    void theWordListsComeFromTheSettings() {
        assertFalse(parser.parse("Sensex 82600 ce kharido 420 tg 450 sl 380") instanceof Result.Call);
        ReaderWords.use(new ReaderWords(List.of("buy", "kharido"), null, null, null, null));
        assertEquals("SENSEX 82600 CE, nearest expiry · buy 420 · SL 380 · target 450",
                read("Sensex 82600 ce kharido 420 tg 450 sl 380"));
        // Other lists keep their defaults.
        assertTrue(read("Sensex 82600 ce buy 420 target 450 stoploss 380").startsWith("SENSEX 82600 CE"));
    }

    // ---- 30 ordinary posts that must not become calls ----------------------------------------------

    @Test
    void thirtyOrdinaryPostsNeverBecomeCalls() {
        String[] posts = {
                "470 to 640 ❤️❤️\n\nAll tg done 👍 \n\nBook your proffit ✅❤️😎",
                "470 to 640",
                "Not active",
                "Active 👍",
                "Wait for active 👍",
                "Sl hit 🎯",
                "Sl hit 💀",
                "500",
                "520",
                "Boom boom 💥",
                "Account handling proffit book 🔥❤️😎",
                "Send Profit Screenshot \n\n@Pihumaster ❤️",
                "Jai shanvariya seth 🙏❤️🌄\n\nGood morning pihu family ❤️",
                "1st tg done ✅",
                "First tg done",
                "420 to 500 ❤️❤️\n\nAll tg done 👍 \n\nBook your proffit ✅❤️",
                "Book your proffit",
                "SL UPDATE 80",
                "ON LEVEL ✅",
                "Market looks strong today",
                "Next call at 10 am",
                "Profit booked by 10 points",
                "Exit now",
                "Hold for target",
                "Sensex 82600 ce exit",
                "Join VIP for more calls 🚀",
                "Tomorrow big move expected 🚀",
                "Loss booked, next trade soon",
                "Nifty at 25250 now",
                "Sensex 83100 ce 210 to 260 🎯"};
        assertEquals(30, posts.length);
        for (String p : posts) {
            ChannelReader reader = new ChannelReader();
            List<ChannelReader.Out> outs = reader.onPost(new ChannelPost(1, -100, 1, null, "NEW", p, Instant.now()));
            for (ChannelReader.Out o : outs) {
                assertFalse(o instanceof ChannelReader.Out.Waiting || o instanceof ChannelReader.Out.Joined, p);
                if (o instanceof ChannelReader.Out.Read r) {
                    assertFalse(r.result() instanceof Result.Call, p);
                }
            }
        }
    }

    // ---- B. Missing parts for every call style --------------------------------------------------------

    private static List<ChannelReader.Out> readAll(String... posts) {
        ChannelReader reader = new ChannelReader();
        Instant at = Instant.parse("2026-12-30T04:17:08Z");
        List<ChannelReader.Out> outs = new ArrayList<>();
        long id = 100;
        for (String text : posts) {
            outs.addAll(reader.onPost(new ChannelPost(id, -100, id, null, "NEW", text, at)));
            id++;
            at = at.plusSeconds(5);
        }
        return outs;
    }

    @Test
    void theUsualLayoutMayAlsoBringItsStopLossOrTargetsInTheNextPost() {
        List<ChannelReader.Out> outs = readAll("Sensex 83100 ce\nBuy - 210 ++\nTg - 230 / 250 / 270 ++", "Sl - 160");
        assertEquals("stop loss", ((ChannelReader.Out.Waiting) outs.get(0)).missing());
        assertEquals(5, ((ChannelReader.Out.Part) outs.get(1)).seconds());
        assertTrue(outs.get(2) instanceof ChannelReader.Out.Joined);

        outs = readAll("Sensex 83100 ce\nBuy - 210 ++", "Sl - 160", "Tg - 230 / 250 / 270 ++");
        assertTrue(outs.get(outs.size() - 1) instanceof ChannelReader.Out.Joined);
    }

    @Test
    void aDifferentOptionInBetweenOrTheSamePartTwiceRefusesIt() {
        List<ChannelReader.Out> outs = readAll("Sensex 83100 ce\nBuy - 210 ++", "Nifty 25250 pe\nBuy - 65 ++\nTg - 75 / 90 ++\nSl 50");
        assertTrue(((ChannelReader.Out.GaveUp) outs.get(1)).why().startsWith("another call came"));
        outs = readAll("Sensex 83100 ce\nBuy - 210 ++\nSl - 160", "Sl - 150");
        assertEquals("the stop loss came twice", ((ChannelReader.Out.GaveUp) outs.get(2)).why());
    }
}
