package com.callpilot.app;

import com.callpilot.core.CallPilotException;
import com.callpilot.core.CommandHandler;
import com.callpilot.core.Notifier;
import com.callpilot.core.TradingEngine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Receives messages by long polling: Telegram answers the open request as soon as a message arrives,
 * so there is no polling delay and no public web address is needed.
 */
public class TelegramBot implements Notifier {
    private static final Logger LOG = Logger.getLogger(TelegramBot.class.getName());

    private final String baseUrl;
    private final boolean enabled;
    private final Set<Long> allowedIds;
    private final JdbcStore store;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ExecutorService outbox = Executors.newSingleThreadExecutor(r -> daemon(r, "telegram-send"));
    private final Set<String> usedHalfButtons = new HashSet<>();
    private volatile boolean running;
    private TradingEngine engine;
    private CommandHandler handler;

    public TelegramBot(String apiUrl, String token, Set<Long> allowedIds, JdbcStore store) {
        this.enabled = token != null && !token.isBlank();
        this.baseUrl = apiUrl + "/bot" + (token == null ? "" : token.trim()) + "/";
        this.allowedIds = Set.copyOf(allowedIds);
        this.store = store;
    }

    public synchronized void start(TradingEngine engine) {
        this.engine = engine;
        this.handler = new CommandHandler(engine);
        if (!enabled) {
            LOG.warning("TELEGRAM_BOT_TOKEN is not set, so Telegram is off. Only the dashboard will work.");
            return;
        }
        if (allowedIds.isEmpty()) {
            LOG.warning("TELEGRAM_ALLOWED_IDS is empty, so nobody can trade yet. Send /id to the bot to see your ID.");
        }
        running = true;
        daemon(this::receiveLoop, "telegram-receive").start();
    }

    public void stop() {
        running = false;
        outbox.shutdown();
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    // ---- Receiving --------------------------------------------------------------------------

    private void receiveLoop() {
        long offset = 0;
        while (running) {
            try {
                JsonNode result = call("getUpdates", Map.of("offset", offset, "timeout", 30,
                        "allowed_updates", List.of("message", "callback_query")), Duration.ofSeconds(45));
                for (JsonNode update : result) {
                    offset = update.path("update_id").asLong() + 1;
                    try {
                        receive(update);
                    } catch (RuntimeException e) {
                        LOG.log(Level.SEVERE, "A Telegram message could not be processed", e);
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (IOException | RuntimeException e) {
                // The exception text is left out on purpose: it can contain the bot token.
                LOG.warning("Telegram is not reachable (" + e.getClass().getSimpleName()
                        + (e instanceof ApiException ? ": " + e.getMessage() : "") + "). Trying again in 3 seconds.");
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ie) {
                    return;
                }
            }
        }
    }

    private void receive(JsonNode update) {
        long started = System.nanoTime();
        Instant receivedAt = Instant.now();
        long updateId = update.path("update_id").asLong();
        JsonNode button = update.path("callback_query");
        boolean isButton = !button.isMissingNode();
        JsonNode message = isButton ? button.path("message") : update.path("message");
        long sender = (isButton ? button : message).path("from").path("id").asLong();
        long chat = message.path("chat").path("id").asLong();
        String text = isButton ? button.path("data").asText("") : message.path("text").asText("").trim();

        if (!message.path("chat").path("type").asText().equals("private")) {
            return;
        }
        if (!isButton && text.equalsIgnoreCase("/id")) {
            queue(chat, "Your Telegram ID is " + sender, null);
            return;
        }
        if (!allowedIds.contains(sender)) {
            LOG.warning("Ignored a message from an unknown Telegram ID: " + sender);
            return;
        }
        Instant sentAt = isButton ? receivedAt : Instant.ofEpochSecond(message.path("date").asLong());
        String reply;
        try {
            if (!store.logMessage(updateId, sender, text, sentAt, receivedAt)) {
                return;
            }
            reply = isButton ? press(text, chat + ":" + message.path("message_id").asLong()) : handler.handle(text, sentAt);
        } catch (RuntimeException e) {
            queue(chat, "Something went wrong inside CallPilot. Send STATUS to check your trades.", null);
            throw e;
        }
        double ms = (System.nanoTime() - started) / 1_000_000.0;
        if (isButton) {
            outbox.execute(() -> post("answerCallbackQuery", Map.of("callback_query_id", button.path("id").asText())));
        }
        queue(chat, reply + String.format(Locale.ENGLISH, "\n(processed in %.0f ms)", Math.ceil(ms)), null);
        store.logReply(updateId, ms, reply);
    }

    private String press(String data, String messageKey) {
        try {
            String[] parts = data.split(":", 2);
            UUID id = UUID.fromString(parts[1]);
            if (parts[0].equals("exit")) {
                return engine.exit(engine.symbolOf(id));
            }
            // A double tap must not sell half twice.
            if (!usedHalfButtons.add(messageKey)) {
                return "That button was already used.";
            }
            try {
                return engine.sellHalf(engine.symbolOf(id));
            } catch (CallPilotException e) {
                usedHalfButtons.remove(messageKey);
                throw e;
            }
        } catch (CallPilotException e) {
            return e.getMessage();
        } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
            return "That button is not valid.";
        }
    }

    // ---- Sending ----------------------------------------------------------------------------

    @Override
    public void send(String text, UUID openCallId) {
        LOG.info(text.replace('\n', ' '));
        allowedIds.forEach(id -> queue(id, text, openCallId));
    }

    private void queue(long chat, String text, UUID openCallId) {
        if (!enabled) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("chat_id", chat);
        body.put("text", text);
        if (openCallId != null) {
            body.put("reply_markup", Map.of("inline_keyboard", List.of(List.of(
                    Map.of("text", "Sell now", "callback_data", "exit:" + openCallId),
                    Map.of("text", "Sell half", "callback_data", "half:" + openCallId)))));
        }
        outbox.execute(() -> post("sendMessage", body));
    }

    private void post(String method, Map<String, Object> body) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                call(method, body, Duration.ofSeconds(10));
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ApiException e) {
                LOG.warning("Telegram refused " + method + ": " + e.getMessage());
                return;
            } catch (IOException | RuntimeException e) {
                LOG.warning("Could not send to Telegram, attempt " + attempt + " (" + e.getClass().getSimpleName() + ")");
            }
        }
    }

    private JsonNode call(String method, Map<String, ?> body, Duration timeout) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + method)).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        JsonNode answer = json.readTree(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
        if (!answer.path("ok").asBoolean()) {
            throw new ApiException(answer.path("description").asText("unknown error"));
        }
        return answer.path("result");
    }

    private static class ApiException extends RuntimeException {
        ApiException(String message) {
            super(message);
        }
    }
}
