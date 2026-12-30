package com.callpilot.app.angel;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/** The real WebSocket, with Java's own client. Joins messages the network delivered in parts. */
public final class JdkStreamConnector implements Stream.Connector {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    @Override
    public Stream.Connection open(URI uri, Map<String, String> headers, Stream.Listener listener) {
        Conn conn = new Conn(listener);
        WebSocket.Builder b = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(15));
        headers.forEach(b::header);
        b.buildAsync(uri, conn).whenComplete((ws, error) -> {
            if (error != null) {
                conn.closed(Secrets.describe(unwrap(error)), isUnauthorized(error));
            }
        });
        return conn;
    }

    private static Throwable unwrap(Throwable e) {
        while (e.getCause() != null && (e instanceof java.util.concurrent.CompletionException
                || e instanceof java.util.concurrent.ExecutionException)) {
            e = e.getCause();
        }
        return e;
    }

    private static boolean isUnauthorized(Throwable e) {
        Throwable t = unwrap(e);
        return t instanceof WebSocketHandshakeException h && h.getResponse().statusCode() == 401;
    }

    /** Joins the parts of one binary message. */
    static final class BinaryJoiner {
        private final ByteArrayOutputStream parts = new ByteArrayOutputStream();

        /** Returns the whole message after its last part, otherwise null. */
        ByteBuffer add(ByteBuffer data, boolean last) {
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            parts.writeBytes(bytes);
            if (!last) {
                return null;
            }
            ByteBuffer whole = ByteBuffer.wrap(parts.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
            parts.reset();
            return whole;
        }
    }

    private static final class Conn implements WebSocket.Listener, Stream.Connection {
        private final Stream.Listener listener;
        private final AtomicBoolean done = new AtomicBoolean();
        private final BinaryJoiner binary = new BinaryJoiner();
        private final StringBuilder text = new StringBuilder();
        private volatile WebSocket ws;
        private CompletableFuture<?> sending = CompletableFuture.completedFuture(null);

        Conn(Stream.Listener listener) {
            this.listener = listener;
        }

        void closed(String reason, boolean auth) {
            if (done.compareAndSet(false, true)) {
                listener.onClosed(reason, auth);
            }
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            ws = webSocket;
            webSocket.request(1);
            listener.onOpen();
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                String whole = text.toString();
                text.setLength(0);
                listener.onText(whole);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            ByteBuffer whole = binary.add(data, last);
            if (whole != null) {
                listener.onBinary(whole);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed("closed by Angel One (code " + statusCode + ")", false);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed(Secrets.describe(error), false);
        }

        /** Sends one after the other, as the WebSocket requires. */
        @Override
        public synchronized void sendText(String message) {
            WebSocket socket = ws;
            if (socket == null) {
                return;
            }
            sending = sending.handle((r, e) -> null).thenCompose(x -> socket.sendText(message, true));
        }

        @Override
        public void close() {
            WebSocket socket = ws;
            if (socket != null) {
                socket.abort();
            }
            done.set(true);
        }
    }
}
