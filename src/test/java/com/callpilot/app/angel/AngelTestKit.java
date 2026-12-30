package com.callpilot.app.angel;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Fakes for the Angel One tests: a clock, a server, a WebSocket and credentials. Nothing reaches Angel One. */
final class AngelTestKit {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    // Fake values only. The tests check that none of them ever appears in a log, message or error.
    static final String API_KEY = "FAKEAPIKEY1";
    static final String CLIENT = "FAKECLIENT34";
    static final String PIN = "9182";
    static final String TOTP_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";
    static final String JWT = "fake-jwt-0123456789";
    static final String FEED_TOKEN = "fake-feed-0123456789";
    static final String REFRESH = "fake-refresh-0123456789";

    static final String LOGIN_OK = "{\"status\":true,\"message\":\"SUCCESS\",\"errorcode\":\"\",\"data\":{\"jwtToken\":\""
            + JWT + "\",\"refreshToken\":\"" + REFRESH + "\",\"feedToken\":\"" + FEED_TOKEN + "\"}}";
    /** A refusal that even repeats the private values, as a badly behaved server might. */
    static final String LOGIN_REFUSED = "{\"status\":false,\"message\":\"Invalid totp for " + CLIENT + " pin " + PIN
            + "\",\"errorcode\":\"AB1050\",\"data\":null}";

    final MutableClock clock = new MutableClock(ZonedDateTime.of(2026, 12, 28, 10, 0, 0, 0, IST).toInstant());
    final FakeServer server = new FakeServer();
    final AngelCredentials credentials = new AngelCredentials(API_KEY, CLIENT, PIN, TOTP_SECRET);
    final AngelHttp http = new AngelHttp("https://fake.angel.test", server, credentials, AngelHttp.ClientInfo.DEFAULT);
    final List<String> told = new ArrayList<>();

    LoginManager logins(Path blockFile) {
        return new LoginManager(new AngelLogin(http, clock), new LoginBlock(blockFile), (text, id) -> told.add(text),
                clock, Set.of(), credentials.maskedClient());
    }

    static final class MutableClock extends Clock {
        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void plus(Duration d) {
            now = now.plus(d);
        }

        void plusSeconds(long s) {
            now = now.plusSeconds(s);
        }

        @Override
        public ZoneId getZone() {
            return IST;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    record Request(URI uri, Map<String, String> headers, String body) {}

    /** Answers by path. An answer may throw IOException to act like a network error. */
    static final class FakeServer implements AngelHttp.Transport {
        interface Answer {
            AngelHttp.Response answer(Request r) throws IOException;
        }

        final List<Request> requests = new ArrayList<>();
        final Map<String, java.util.Deque<Answer>> answers = new HashMap<>();
        final Map<String, Answer> always = new HashMap<>();

        void always(String path, Answer a) {
            always.put(path, a);
        }

        void next(String path, Answer a) {
            answers.computeIfAbsent(path, p -> new java.util.ArrayDeque<>()).add(a);
        }

        long count(String path) {
            return requests.stream().filter(r -> r.uri().getPath().equals(path)).count();
        }

        @Override
        public AngelHttp.Response post(URI uri, Map<String, String> headers, String body, Duration timeout)
                throws IOException {
            Request r = new Request(uri, Map.copyOf(headers), body);
            requests.add(r);
            java.util.Deque<Answer> q = answers.get(uri.getPath());
            Answer a = q != null && !q.isEmpty() ? q.poll() : always.get(uri.getPath());
            if (a == null) {
                return new AngelHttp.Response(404, "");
            }
            return a.answer(r);
        }
    }

    static AngelHttp.Response ok(String body) {
        return new AngelHttp.Response(200, body);
    }

    /** A fake WebSocket that remembers what was sent and lets the test send messages. */
    static final class FakeConnector implements Stream.Connector {
        final List<FakeConnection> opened = new ArrayList<>();

        @Override
        public Stream.Connection open(URI uri, Map<String, String> headers, Stream.Listener listener) {
            FakeConnection c = new FakeConnection(uri, Map.copyOf(headers), listener);
            opened.add(c);
            return c;
        }

        FakeConnection last() {
            return opened.get(opened.size() - 1);
        }
    }

    static final class FakeConnection implements Stream.Connection {
        final URI uri;
        final Map<String, String> headers;
        final Stream.Listener listener;
        final List<String> sent = new ArrayList<>();
        boolean closed;

        FakeConnection(URI uri, Map<String, String> headers, Stream.Listener listener) {
            this.uri = uri;
            this.headers = headers;
            this.listener = listener;
        }

        @Override
        public void sendText(String text) {
            sent.add(text);
        }

        @Override
        public void close() {
            closed = true;
        }

        void open() {
            listener.onOpen();
        }

        void serverCloses(boolean authRejected) {
            listener.onClosed(authRejected ? "HTTP 401" : "connection reset", authRejected);
        }

        /** Sends one LTP message as Angel One does: 51 bytes, little endian, price in paise. */
        void price(int exchangeType, String token, long exchangeTimeMillis, long paise) {
            listener.onBinary(ltp(exchangeType, token, exchangeTimeMillis, paise));
        }
    }

    static ByteBuffer ltp(int exchangeType, String token, long exchangeTimeMillis, long paise) {
        ByteBuffer b = ByteBuffer.allocate(LtpPacket.SIZE).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 1).put((byte) exchangeType);
        byte[] t = token.getBytes(StandardCharsets.US_ASCII);
        byte[] field = new byte[25];
        System.arraycopy(t, 0, field, 0, t.length);
        b.put(field);
        b.putLong(1234L).putLong(exchangeTimeMillis).putLong(paise);
        b.flip();
        return b;
    }
}
