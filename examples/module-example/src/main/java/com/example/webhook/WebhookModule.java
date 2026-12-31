package com.example.webhook;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.AlertView.Severity;
import cloud.aether.api.model.CloudEvent;
import cloud.aether.api.model.EventTypes;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Json;
import cloud.aether.module.AetherModule;
import cloud.aether.module.ModuleContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * Sends alerts and selected events to a webhook.
 *
 * <p>It shows what most modules need: typed configuration with a secret, infrastructure events, a repeated task, a REST
 * endpoint of its own, and alerts. Everything registered through the context disappears when the module is disabled, so
 * only the HTTP client has to be closed here.
 */
public final class WebhookModule implements AetherModule {
    private static final Logger LOG = LoggerFactory.getLogger(WebhookModule.class);
    private static final int MAX_WAITING = 1000;
    private static final int ATTEMPTS_BEFORE_ALERT = 3;

    /**
     * The module's configuration. Unset fields are null or 0 and get their default in the constructor.
     *
     * @param url             address of the webhook; it is listed under {@code secrets} in the descriptor, so it is stored encrypted
     * @param format          {@code discord} sends {@code {"content": …}}, {@code json} sends the event as it is
     * @param minimumSeverity least important alerts to send
     * @param events          more events to send, such as {@code ServerCrashed}
     */
    public record Config(String url, String format, Severity minimumSeverity, List<String> events) {
        public Config {
            format = format == null ? "discord" : format;
            minimumSeverity = minimumSeverity == null ? Severity.WARNING : minimumSeverity;
            events = events == null ? List.of() : List.copyOf(events);
        }
    }

    private final LinkedBlockingDeque<String> waiting = new LinkedBlockingDeque<>(MAX_WAITING);
    private Config config;
    private ModuleContext context;
    private HttpClient http;
    private int failures;

    @Override
    public void onEnable(ModuleContext context) {
        enable(context, "https://");
    }

    /** Tests pass another prefix, to use a local server without TLS. */
    void enable(ModuleContext context, String prefix) {
        this.context = context;
        config = context.config(Config.class);
        if (config.url() == null || !config.url().startsWith(prefix)) {
            // The message is shown to the administrator, and the module stays off.
            throw AetherException.invalid("Set 'url' to the https:// address of the webhook");
        }
        if (!List.of("discord", "json").contains(config.format())) {
            throw AetherException.invalid("'format' must be discord or json");
        }
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        // Event handlers must return quickly. This one only fills a queue, and the task below does the slow part.
        context.onEvent(this::onEvent);
        context.repeat("send", Duration.ofSeconds(1), this::send);
        context.route("POST", "/test", "modules.webhook.manage", request -> {
            post(message("Test message, requested by " + request.user(), Json.tree(Map.of("user", request.user()))));
            return Map.of("sent", true);
        });
    }

    @Override
    public void onDisable() {
        waiting.clear();
        if (http != null) {
            http.shutdownNow();
        }
    }

    private void onEvent(CloudEvent event) {
        switch (event.type()) {
            case EventTypes.ALERT_OPENED, EventTypes.ALERT_RESOLVED -> {
                var alert = Json.mapper().treeToValue(event.data(), AlertView.class);
                // Not about itself: when the webhook is down, a message about that would only fail as well.
                if (alert.severity().compareTo(config.minimumSeverity()) >= 0 && !alert.rule().startsWith("webhook.")) {
                    enqueue(message(event.type().equals(EventTypes.ALERT_OPENED)
                        ? "**%s: %s** %s".formatted(alert.severity(), alert.subjectName(), alert.message())
                        : "**Resolved: %s** %s".formatted(alert.subjectName(), alert.message()), event.data()));
                }
            }
            default -> {
                if (config.events().contains(event.type())) {
                    enqueue(message(event.type() + " " + event.data().path("name").asString(""), event.data()));
                }
            }
        }
    }

    private String message(String text, JsonNode data) {
        // Names and messages come from the network, so Discord must not turn them into mentions.
        return Json.write(config.format().equals("json") ? Map.of("text", text, "data", data)
            : Map.of("content", text.length() > 1900 ? text.substring(0, 1900) + "…" : text, "allowed_mentions", Map.of("parse", List.of())));
    }

    private void enqueue(String message) {
        while (!waiting.offerLast(message)) {
            waiting.pollFirst();
        }
    }

    /** Sends what is waiting. A message that fails goes back to the front and is tried again in the next run. */
    private void send() {
        for (var message = waiting.pollFirst(); message != null; message = waiting.pollFirst()) {
            try {
                post(message);
                failures = 0;
                context.resolveAlert("unreachable", "webhook");
            } catch (AetherException e) {
                waiting.offerFirst(message);
                if (++failures == ATTEMPTS_BEFORE_ALERT) {
                    LOG.warn("Messages are waiting: {}", e.getMessage());
                    context.alert("unreachable", Severity.WARNING, "webhook", e.getMessage());
                }
                return;
            }
        }
    }

    private void post(String message) {
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create(config.url())).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(message)).build(), HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 != 2) {
                throw AetherException.conflict("The webhook answered with status " + response.statusCode());
            }
        } catch (IOException e) {
            // Without the address, which is a secret.
            throw AetherException.conflict("The webhook can't be reached: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw AetherException.conflict("Interrupted while sending");
        }
    }
}
