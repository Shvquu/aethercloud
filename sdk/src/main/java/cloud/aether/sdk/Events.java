package cloud.aether.sdk;

import cloud.aether.api.model.CloudEvent;
import cloud.aether.api.model.EventTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Live events over one WebSocket connection, which is opened with the first subscription, shared by all of them and
 * restored after interruptions. Events during an interruption are not repeated; {@link #onConnected} tells when to read
 * the current state again.
 *
 * <p>Handlers run one after the other on a thread of the client and may block it, but then delay later events.
 */
public final class Events implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(Events.class);
    /** The controller answers pings, so silence for this long means the connection is dead. */
    private static final long PING_SECONDS = 20;

    /** Ends the subscription. */
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    private record Handler(String type, Consumer<CloudEvent> consumer) {
    }

    private record Console(String instance, Consumer<List<String>> consumer) {
    }

    private final Transport transport;
    private final List<Handler> handlers = new CopyOnWriteArrayList<>();
    private final List<Console> consoles = new CopyOnWriteArrayList<>();
    private final List<Runnable> connected = new CopyOnWriteArrayList<>();
    private final List<Consumer<AetherApiException>> failures = new CopyOnWriteArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();
    private ScheduledExecutorService timer;
    private ExecutorService delivery;
    private WebSocket socket;
    private CompletableFuture<?> sending = CompletableFuture.completedFuture(null);
    private boolean alive;
    private boolean closed;

    Events(Transport transport) {
        this.transport = transport;
    }

    /** Receives events of one type, or of every type with {@code "*"}. See {@link EventTypes}. */
    public Subscription on(String type, Consumer<CloudEvent> handler) {
        var entry = new Handler(type, handler);
        handlers.add(entry);
        update();
        return () -> {
            handlers.remove(entry);
            update();
        };
    }

    /** Receives the payload of one type of event converted to a model class, for example {@code InstanceView} for ServerStarted. */
    public <T> Subscription on(String type, Class<T> payload, Consumer<T> handler) {
        return on(type, event -> handler.accept(Transport.JSON.treeToValue(event.data(), payload)));
    }

    /** Follows the console of a server or proxy, beginning with new lines. */
    public Subscription console(String instance, Consumer<List<String>> handler) {
        var entry = new Console(instance, handler);
        consoles.add(entry);
        update();
        return () -> {
            consoles.remove(entry);
            synchronized (this) {
                if (socket != null && consoles.stream().noneMatch(c -> c.instance().equals(instance))) {
                    send(Map.of("type", "console", "instance", instance, "enabled", false));
                }
            }
        };
    }

    /** Runs after the connection was established, also again after an interruption. */
    public Subscription onConnected(Runnable handler) {
        connected.add(handler);
        return () -> connected.remove(handler);
    }

    /** Reports requests the controller refused, such as a console without permission, and rejected connections. */
    public Subscription onError(Consumer<AetherApiException> handler) {
        failures.add(handler);
        return () -> failures.remove(handler);
    }

    // ---- connection ----------------------------------------------------------------------------------------------

    private synchronized void update() {
        if (closed) {
            throw new IllegalStateException("The client is closed");
        }
        if (timer == null) {
            timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("aether-events-timer").factory());
            delivery = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("aether-events").factory());
            timer.execute(this::connect);
            timer.scheduleWithFixedDelay(this::ping, PING_SECONDS, PING_SECONDS, TimeUnit.SECONDS);
        } else if (socket != null) {
            announce();
        }
    }

    private void connect() {
        transport.webSocket(attempts.get(), new Listener()).whenComplete((opened, error) -> {
            if (error == null) {
                opened(opened);
                return;
            }
            var cause = error.getCause() == null ? error : error.getCause();
            if (cause instanceof WebSocketHandshakeException handshake && handshake.getResponse().statusCode() == 401) {
                fail(new AetherApiException(401, "UNAUTHENTICATED", "The token is not accepted for the event stream", List.of(), null, cause));
            }
            retry(cause.toString());
        });
    }

    private synchronized void opened(WebSocket opened) {
        if (closed) {
            opened.abort();
            return;
        }
        socket = opened;
        alive = true;
        attempts.set(0);
        sending = CompletableFuture.completedFuture(null);
        announce();
        deliver(() -> connected.forEach(Runnable::run));
    }

    private void announce() {
        var types = new TreeSet<String>();
        handlers.forEach(h -> types.add(h.type()));
        send(Map.of("type", "subscribe", "events", types));
        consoles.stream().map(Console::instance).distinct().forEach(i -> send(Map.of("type", "console", "instance", i, "enabled", true)));
    }

    /** WebSocket allows one send at a time, so they are chained. */
    private synchronized void send(Object message) {
        var target = socket;
        if (target != null) {
            var text = Transport.JSON.writeValueAsString(message);
            sending = sending.handle((r, e) -> null).thenCompose(r -> target.sendText(text, true)).exceptionally(e -> null);
        }
    }

    private synchronized void ping() {
        if (socket != null) {
            if (!alive) {
                socket.abort();
                lost(socket, "no answer");
                return;
            }
            alive = false;
            send(Map.of("type", "ping"));
        }
    }

    private synchronized void lost(WebSocket which, String reason) {
        if (socket == which && which != null) {
            socket = null;
            retry(reason);
        }
    }

    private synchronized void retry(String reason) {
        if (!closed) {
            int attempt = attempts.incrementAndGet();
            long delay = Math.min(30_000, 250L << Math.min(attempt, 7));
            LOG.debug("Event stream interrupted ({}); trying again in {} ms", reason, delay);
            timer.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
        }
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder text = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                var message = text.toString();
                text.setLength(0);
                received(message);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int status, String reason) {
            lost(webSocket, "closed with " + status + " " + reason);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            lost(webSocket, error.toString());
        }
    }

    private void received(String message) {
        synchronized (this) {
            alive = true;
        }
        JsonNode node;
        try {
            node = Transport.JSON.readTree(message);
        } catch (JacksonException e) {
            LOG.warn("Ignoring an unreadable message from the controller");
            return;
        }
        if (!node.has("permission")) {
            if (node.path("type").asString("").equals("error")) {
                fail(new AetherApiException(0, node.path("code").asString("INVALID_REQUEST"), node.path("message").asString(""), List.of(), null, null));
            }
            return;
        }
        var event = Transport.JSON.treeToValue(node, CloudEvent.class);
        if (event.type().equals(EventTypes.CONSOLE_LINES)) {
            var id = event.data().path("instanceId").asString("");
            var name = event.data().path("name").asString("");
            var lines = event.data().path("lines").valueStream().map(JsonNode::asString).toList();
            deliver(() -> consoles.stream().filter(c -> c.instance().equals(id) || c.instance().equalsIgnoreCase(name)).forEach(c -> c.consumer().accept(lines)));
            return;
        }
        for (var handler : handlers) {
            if (handler.type().equals("*") || handler.type().equals(event.type())) {
                deliver(() -> handler.consumer().accept(event));
            }
        }
    }

    private void fail(AetherApiException error) {
        deliver(() -> failures.forEach(f -> f.accept(error)));
    }

    private synchronized void deliver(Runnable task) {
        if (!closed) {
            delivery.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    LOG.error("An event handler failed", e);
                }
            });
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (timer != null) {
            timer.shutdownNow();
            delivery.shutdown();
        }
        if (socket != null) {
            socket.abort();
            socket = null;
        }
    }
}
