package com.callpilot.app.angel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Prices arrive in paise on the stream and in rupees from the quote; both must come out in rupees. */
class LtpPacketTest {
    @Test
    void streamPricesArePaise() {
        LtpPacket p = LtpPacket.parse(AngelTestKit.ltp(2, "35235", 1_798_434_000_000L, 42_005));
        assertEquals(new BigDecimal("420.05"), p.price());
        assertEquals("35235", p.token());
        assertEquals(2, p.exchangeType());
        assertEquals(1_798_434_000_000L, p.exchangeTimeMillis());
        // A SENSEX premium of ₹1,234.50 and a stock at ₹0.05
        assertEquals(new BigDecimal("1234.50"), LtpPacket.parse(AngelTestKit.ltp(4, "1124805", 1, 123_450)).price());
        assertEquals(new BigDecimal("0.05"), LtpPacket.parse(AngelTestKit.ltp(1, "3045", 1, 5)).price());
    }

    @Test
    void longerQuoteMessagesStartTheSameWay() {
        ByteBuffer small = AngelTestKit.ltp(1, "3045", 1, 81_250);
        ByteBuffer big = ByteBuffer.allocate(123).order(java.nio.ByteOrder.LITTLE_ENDIAN).put(small);
        big.flip();
        big.limit(123);
        assertEquals(new BigDecimal("812.50"), LtpPacket.parse(big).price());
    }

    @Test
    void shortOrEmptyMessagesAreIgnored() {
        ByteBuffer b = AngelTestKit.ltp(1, "3045", 1, 100);
        b.limit(50);
        assertNull(LtpPacket.parse(b));
        assertNull(LtpPacket.parse(AngelTestKit.ltp(1, "", 1, 100)));
    }

    @Test
    void aMessageSplitByTheNetworkIsJoined() {
        ByteBuffer whole = AngelTestKit.ltp(2, "35235", 1, 42_005);
        ByteBuffer first = whole.duplicate();
        first.limit(20);
        ByteBuffer second = whole.duplicate();
        second.position(20);
        JdkStreamConnector.BinaryJoiner joiner = new JdkStreamConnector.BinaryJoiner();
        assertNull(joiner.add(first, false));
        assertEquals(new BigDecimal("420.05"), LtpPacket.parse(joiner.add(second, true)).price());
    }

    @Test
    void quotePricesAreRupeesWithTradeTimeAndBestBid() throws Exception {
        String body = """
                {"status":true,"message":"SUCCESS","errorcode":"","data":{"fetched":[
                 {"exchange":"NFO","tradingSymbol":"NIFTY29DEC2626000PE","symbolToken":"2002","ltp":195.35,
                  "exchTradeTime":"28-Dec-2026 10:14:02","depth":{"buy":[{"price":195.1,"quantity":650,"orders":3}],
                  "sell":[{"price":195.6,"quantity":130,"orders":1}]}},
                 {"exchange":"NSE","symbolToken":"3045","ltp":568,"exchTradeTime":"not a time","depth":{"buy":[{"price":0}]}}
                ],"unfetched":[]}}""";
        List<QuoteClient.Quote> q = QuoteClient.parse(
                new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(body), AngelTestKit.IST);
        assertEquals(new BigDecimal("195.35"), q.get(0).ltp());
        assertEquals(new BigDecimal("195.1"), q.get(0).bestBid());
        assertEquals(ZonedDateTime.of(2026, 12, 28, 10, 14, 2, 0, AngelTestKit.IST).toInstant(), q.get(0).lastTrade());
        assertEquals(new BigDecimal("568"), q.get(1).ltp());
        Instant unknown = q.get(1).lastTrade();
        assertNull(unknown, "a trade time in another shape is unknown, never fresh");
        assertNull(q.get(1).bestBid(), "a bid of 0 means no buyer");
    }
}
