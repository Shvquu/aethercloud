package com.example.webhook;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.AlertView.Severity;
import cloud.aether.api.model.EventTypes;
import cloud.aether.module.testing.TestModuleContext;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookModuleTest {
    private final List<String> received = new CopyOnWriteArrayList<>();
    private volatile int status = 204;
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (status == 204) {
                received.add(body);
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private TestModuleContext enable(String options) {
        var context = new TestModuleContext("{\"url\":\"http://127.0.0.1:%d/hook\"%s}".formatted(server.getAddress().getPort(), options));
        new WebhookModule().enable(context, "http://127.0.0.1:");
        return context;
    }

    private static AlertView alert(String rule, Severity severity) {
        return new AlertView("alert_1", rule, severity, "root", "root_1", "eu-1", "The node agent does not respond", Instant.now(), null);
    }

    @Test
    void sendsAlertsAndChosenEvents() {
        var context = enable(",\"events\":[\"ServerCrashed\"]");
        context.emit(EventTypes.ALERT_OPENED, alert("root-unreachable", Severity.CRITICAL));
        context.emit(EventTypes.ALERT_OPENED, alert("hint", Severity.INFO));
        context.emit(EventTypes.SERVER_CRASHED, Map.of("name", "Lobby-1"));
        context.emit(EventTypes.SERVER_STARTED, Map.of("name", "Lobby-2"));
        context.run("send");
        assertThat(received).hasSize(2);
        assertThat(received.getFirst()).contains("**CRITICAL: eu-1** The node agent does not respond", "\"parse\":[]");
        assertThat(received.getLast()).contains("ServerCrashed Lobby-1");
    }

    @Test
    void keepsMessagesUntilTheWebhookIsBack() {
        var context = enable("");
        status = 500;
        context.emit(EventTypes.ALERT_OPENED, alert("root-unreachable", Severity.CRITICAL));
        for (int i = 0; i < 3; i++) {
            context.run("send");
        }
        assertThat(context.alerts).containsKey("unreachable");
        status = 204;
        context.run("send");
        assertThat(received).hasSize(1);
        assertThat(context.alerts).isEmpty();
    }

    @Test
    void sendsATestMessage() throws Exception {
        assertThat(enable(",\"format\":\"json\"").call("POST", "/test", Map.of(), null)).isEqualTo(Map.of("sent", true));
        assertThat(received.getFirst()).contains("requested by tester");
    }

    @Test
    void needsAnHttpsAddress() {
        assertThatThrownBy(() -> new WebhookModule().onEnable(new TestModuleContext("{\"url\":\"http://example.com\"}"))).hasMessageContaining("https://");
        assertThatThrownBy(() -> new WebhookModule().onEnable(new TestModuleContext("{}"))).hasMessageContaining("Set 'url'");
    }
}
