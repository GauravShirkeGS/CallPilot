package com.callpilot.app.angel;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * One binary price message of the WebSocket 2.0 stream (official docs, WebSocket2 page, checked 27 Dec 2026).
 * Little endian. Byte 0 mode, byte 1 exchange type, bytes 2-26 token as text ended by a zero byte, 27 sequence number
 * (int64), 35 exchange time in epoch milliseconds (int64), 43 last traded price in paise (int64). An LTP message has
 * 51 bytes; Quote and SnapQuote messages are longer and start the same way.
 * The docs table calls the price "int32" but gives it 8 bytes, and the official SDKs read 8 bytes, so it is read as
 * int64. Prices are in paise: divide by 100 (currencies use another divisor, but CallPilot has none).
 */
public record LtpPacket(int mode, int exchangeType, String token, long sequence, long exchangeTimeMillis,
                        BigDecimal price) {
    public static final int SIZE = 51;

    /** Null when the message is too short or has no token. */
    public static LtpPacket parse(ByteBuffer message) {
        ByteBuffer b = message.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int start = b.position();
        if (b.remaining() < SIZE) {
            return null;
        }
        int mode = b.get(start) & 0xff;
        int exchange = b.get(start + 1) & 0xff;
        byte[] raw = new byte[25];
        b.get(start + 2, raw);
        int len = 0;
        while (len < raw.length && raw[len] != 0) {
            len++;
        }
        String token = new String(raw, 0, len, StandardCharsets.US_ASCII).trim();
        if (token.isEmpty()) {
            return null;
        }
        long sequence = b.getLong(start + 27);
        long time = b.getLong(start + 35);
        long paise = b.getLong(start + 43);
        return new LtpPacket(mode, exchange, token, sequence, time, BigDecimal.valueOf(paise, 2));
    }
}
