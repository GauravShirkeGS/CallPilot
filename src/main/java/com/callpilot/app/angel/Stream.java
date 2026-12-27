package com.callpilot.app.angel;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Map;

/** The WebSocket, as small interfaces, so tests can use a fake one. */
public final class Stream {
    private Stream() {
    }

    public interface Connector {
        /** Starts connecting and returns at once. The listener hears onOpen, or onClosed if it fails. */
        Connection open(URI uri, Map<String, String> headers, Listener listener);
    }

    public interface Connection {
        void sendText(String text);

        void close();
    }

    /** Called on the WebSocket's own thread. Messages arrive whole, even when the network split them. */
    public interface Listener {
        void onOpen();

        void onText(String text);

        void onBinary(ByteBuffer message);

        /** Called once per connection. authRejected is true when the server refused the session (HTTP 401). */
        void onClosed(String reason, boolean authRejected);
    }
}
