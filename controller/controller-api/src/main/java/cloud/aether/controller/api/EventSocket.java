package cloud.aether.controller.api;

import cloud.aether.api.model.CloudEvent;
import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.Permissions;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Ids;
import cloud.aether.common.util.Json;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.security.AccountService;
import cloud.aether.controller.security.Principal;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import tools.jackson.core.JacksonException;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Event stream at {@code /api/v1/ws}. Clients receive nothing until they subscribe, and then only events their permissions
 * cover. Permissions are checked again every half minute, so a revoked token or ended session loses the stream.
 */
@Component
class EventSocket extends TextWebSocketHandler implements HandshakeInterceptor {
    private static final Logger LOG = LoggerFactory.getLogger(EventSocket.class);
    private static final int QUEUE = 2_000;
    private static final int MAX_CONSOLES = 8;

    /**
     * Message from a client.
     *
     * @param type     {@code subscribe} (replaces the subscription), {@code console} or {@code ping}
     * @param events   event types, or {@code *}
     * @param instance id or name for {@code console}
     */
    record Command(String type, List<String> events, String instance, Boolean enabled) {
    }

    private static final class Client {
        final WebSocketSession session;
        final String secret;
        final String ip;
        final Map<String, AutoCloseable> consoles = new ConcurrentHashMap<>();
        volatile Principal principal;
        volatile Set<String> events = Set.of();
        final LinkedBlockingQueue<Object> outbound = new LinkedBlockingQueue<>(QUEUE);
        final Thread writer = Thread.ofVirtual().name("aether-ws-write").unstarted(this::write);

        Client(WebSocketSession session, String secret, String ip, Principal principal) {
            this.session = session;
            this.secret = secret;
            this.ip = ip;
            this.principal = principal;
        }

        /** Each client has its own writer, so a slow one cannot delay the others. */
        private void write() {
            try {
                while (session.isOpen()) {
                    session.sendMessage(new TextMessage(Json.write(outbound.take())));
                }
            } catch (InterruptedException e) {
                // The connection was closed.
            } catch (IOException | RuntimeException e) {
                LOG.debug("Dropping WebSocket client: {}", e.toString());
                end(CloseStatus.SESSION_NOT_RELIABLE);
            }
        }

        void send(Object message) {
            if (!outbound.offer(message)) {
                end(CloseStatus.SESSION_NOT_RELIABLE);
            }
        }

        void end(CloseStatus status) {
            Thread.ofVirtual().start(() -> {
                try {
                    session.close(status);
                } catch (IOException | RuntimeException e) {
                    LOG.debug("Closing a WebSocket failed", e);
                }
            });
        }

        boolean wants(CloudEvent event) {
            return (events.contains("*") || events.contains(event.type())) && principal.can(event.permission());
        }
    }

    private final ControllerCore core;
    private final AccountService accounts;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final AutoCloseable subscription;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("aether-ws-check").factory());

    EventSocket(ControllerCore core) {
        this.core = core;
        this.accounts = core.accounts();
        subscription = core.events().subscribe("websocket", this::broadcast);
        timer.scheduleWithFixedDelay(this::recheck, 30, 30, TimeUnit.SECONDS);
    }

    // ---- handshake -----------------------------------------------------------------------------------------------

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Map<String, Object> attributes) {
        // The filter has authenticated the request already.
        var servlet = ((ServletServerHttpRequest) request).getServletRequest();
        var principal = Web.principal(servlet);
        if (principal.isEmpty()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        attributes.put("principal", principal.get());
        attributes.put("secret", Web.bearer(servlet).or(() -> Web.cookie(servlet)).orElseThrow());
        attributes.put("ip", Web.ip(servlet));
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception failure) {
        // Nothing to do.
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(16 * 1024);
        var attributes = session.getAttributes();
        var client = new Client(session, (String) attributes.get("secret"), (String) attributes.get("ip"), (Principal) attributes.get("principal"));
        clients.put(session.getId(), client);
        client.writer.start();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        var client = clients.remove(session.getId());
        if (client != null) {
            client.consoles.values().forEach(EventSocket::closeQuietly);
            client.writer.interrupt();
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) {
        LOG.debug("WebSocket {} failed: {}", session.getId(), error.toString());
    }

    // ---- messages ------------------------------------------------------------------------------------------------

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        var client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        try {
            var command = Json.read(message.getPayload(), Command.class);
            switch (String.valueOf(command.type())) {
                case "subscribe" -> {
                    client.events = command.events() == null ? Set.of("*") : Set.copyOf(command.events());
                    client.send(Map.of("type", "subscribed", "events", client.events));
                }
                case "console" -> console(client, command);
                case "ping" -> client.send(Map.of("type", "pong"));
                default -> client.send(Map.of("type", "error", "message", "Unknown message type"));
            }
        } catch (JacksonException e) {
            client.send(Map.of("type", "error", "message", "Not a valid message"));
        } catch (AetherException e) {
            client.send(Map.of("type", "error", "code", e.code().name(), "message", e.getMessage()));
        }
    }

    private void console(Client client, Command command) {
        client.principal.require(Permissions.INSTANCES_CONSOLE);
        var instance = core.instanceRepository().find(String.valueOf(command.instance()))
            .orElseThrow(() -> AetherException.notFound("Instance", String.valueOf(command.instance())));
        closeQuietly(client.consoles.remove(instance.id()));
        boolean enabled = command.enabled() == null || command.enabled();
        Runnable answer = () -> client.send(Map.of("type", "console", "instanceId", instance.id(), "enabled", enabled));
        if (enabled) {
            if (client.consoles.size() >= MAX_CONSOLES) {
                throw AetherException.conflict("At most " + MAX_CONSOLES + " consoles per connection");
            }
            var watch = core.consoles().watch(instance, lines -> client.send(new CloudEvent(Ids.next("evt"), EventTypes.CONSOLE_LINES,
                Instant.now(), Permissions.INSTANCES_CONSOLE, Json.tree(Map.of("instanceId", instance.id(), "name", instance.name(),
                "kind", instance.kind() == InstanceKind.PROXY ? "PROXY" : "SERVER", "lines", lines)))));
            client.consoles.put(instance.id(), watch);
            // Clients load the log after this answer, so it has to wait until the node sends everything that is not in there.
            watch.started().thenRun(answer);
        } else {
            answer.run();
        }
    }

    private void broadcast(CloudEvent event) {
        for (var client : clients.values()) {
            if (client.wants(event)) {
                client.send(event);
            }
        }
    }

    private void recheck() {
        for (var client : clients.values()) {
            try {
                var current = accounts.authenticate(client.secret, client.ip);
                if (current.isEmpty()) {
                    client.end(CloseStatus.POLICY_VIOLATION.withReason("signed out"));
                } else {
                    client.principal = current.get();
                    if (!current.get().can(Permissions.INSTANCES_CONSOLE)) {
                        client.consoles.values().forEach(EventSocket::closeQuietly);
                        client.consoles.clear();
                    }
                }
            } catch (RuntimeException e) {
                LOG.debug("Checking a WebSocket client failed", e);
            }
        }
    }

    private static void closeQuietly(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception e) {
                LOG.debug("Closing a console stream failed", e);
            }
        }
    }

    @PreDestroy
    void shutdown() throws Exception {
        timer.shutdownNow();
        subscription.close();
        for (var client : clients.values()) {
            client.session.close(CloseStatus.GOING_AWAY);
        }
    }
}
