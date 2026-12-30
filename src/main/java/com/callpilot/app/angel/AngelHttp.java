package com.callpilot.app.angel;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sends POST requests to Angel One. Refuses every path that is not in AngelEndpoints.ALLOWED, before anything is
 * sent. Never logs a request or response body or header.
 */
public final class AngelHttp {
    public record Response(int status, String body) {}

    /** The network part, replaced by a fake server in tests. */
    public interface Transport {
        Response post(URI uri, Map<String, String> headers, String body, Duration timeout)
                throws IOException, InterruptedException;
    }

    /** The required client headers. The docs ask for them; Angel One checks the IP only for order requests. */
    public record ClientInfo(String localIp, String publicIp, String macAddress) {
        public static final ClientInfo DEFAULT = new ClientInfo("127.0.0.1", "127.0.0.1", "00:00:00:00:00:00");
    }

    private final String base;
    private final Transport transport;
    private final AngelCredentials credentials;
    private final ClientInfo client;

    public AngelHttp(String base, Transport transport, AngelCredentials credentials, ClientInfo client) {
        if (!base.startsWith("https://")) {
            throw new IllegalArgumentException("The Angel One API address must start with https://");
        }
        this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        this.transport = transport;
        this.credentials = credentials;
        this.client = client;
    }

    /** jwt is null only for the login request. */
    public Response post(String path, String jwt, String body) throws IOException, InterruptedException {
        AngelEndpoints.check(path);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");
        headers.put("X-UserType", "USER");
        headers.put("X-SourceID", "WEB");
        headers.put("X-ClientLocalIP", client.localIp());
        headers.put("X-ClientPublicIP", client.publicIp());
        headers.put("X-MACAddress", client.macAddress());
        headers.put("X-PrivateKey", credentials.apiKey());
        if (jwt != null) {
            headers.put("Authorization", "Bearer " + jwt);
        }
        return transport.post(URI.create(base + path), headers, body, Duration.ofSeconds(15));
    }

    AngelCredentials credentials() {
        return credentials;
    }

    /** The real network, with Java's own HTTP client. */
    public static Transport jdk() {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        return (uri, headers, body, timeout) -> {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            headers.forEach(b::header);
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(r.statusCode(), r.body());
        };
    }
}
