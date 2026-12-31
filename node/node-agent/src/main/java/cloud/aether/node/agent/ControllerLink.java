package cloud.aether.node.agent;

import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.Outbox;
import cloud.aether.protocol.Protocol;
import cloud.aether.protocol.message.Handshake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Keeps the node connected to the leading controller. While no controller can be reached the servers keep running,
 * important events wait in the outbox, and connection attempts continue with growing pauses.
 */
final class ControllerLink implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ControllerLink.class);
    private static final Duration DRAIN = Duration.ofSeconds(10);
    private static final long MAX_PAUSE_MS = 15_000;

    /** What the agent contributes to a connection. */
    interface Handler {
        Handshake.NodeSnapshot snapshot();

        /** The controller has accepted the snapshot. */
        void connected(Handshake.NodeSnapshot sent, Handshake.SnapshotResult result);

        Object heartbeat();

        /** Messages the controller may send. */
        void register(Dispatcher<Connection> dispatcher);
    }

    private final NodeIdentity identity;
    private final List<String> controllers;
    private final Path epochFile;
    private final Connection.Options options;
    private final Handler handler;
    private final Outbox outbox = new Outbox(20_000);
    private final String bootId = UUID.randomUUID().toString();
    private volatile Connection current;
    private volatile boolean closed;
    private Thread thread;

    ControllerLink(NodeIdentity identity, List<String> controllers, Path epochFile, Connection.Options options, Handler handler) {
        this.identity = identity;
        this.controllers = controllers.isEmpty() ? List.of(identity.controller()) : controllers;
        this.epochFile = epochFile;
        this.options = options;
        this.handler = handler;
    }

    void start() {
        thread = Thread.ofVirtual().name("aether-controller-link").start(this::run);
    }

    /** Queues an event that must reach the controller. */
    void publish(Object event) {
        outbox.publish(event);
    }

    /** Sends an event if a controller is connected. */
    boolean send(Object event) {
        var connection = current;
        return connection != null && connection.send(event);
    }

    boolean sendDroppable(Object event) {
        var connection = current;
        return connection != null && connection.sendDroppable(event);
    }

    <T> CompletableFuture<T> request(Object message, Class<T> type) {
        var connection = current;
        return connection == null ? CompletableFuture.failedFuture(new AetherException(ErrorCode.NODE_UNAVAILABLE, "No controller is connected"))
            : connection.request(message, type);
    }

    <T> CompletableFuture<T> request(Object message, Class<T> type, Duration timeout) {
        var connection = current;
        return connection == null ? CompletableFuture.failedFuture(new AetherException(ErrorCode.NODE_UNAVAILABLE, "No controller is connected"))
            : connection.request(message, type, timeout);
    }

    boolean isConnected() {
        return current != null;
    }

    private void run() {
        long pause = 500;
        for (int i = 0; !closed; i++) {
            var address = controllers.get(i % controllers.size());
            long started = System.nanoTime();
            try {
                session(address);
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                LOG.warn("Controller {}: {}", address, describe(e));
            }
            if (Duration.ofNanos(System.nanoTime() - started).toSeconds() > 30) {
                pause = 500; // It was a working connection; come back quickly.
            }
            if (closed) {
                return;
            }
            try {
                // The jitter keeps a large network from reconnecting in one instant.
                Thread.sleep(pause / 2 + ThreadLocalRandom.current().nextLong(pause));
            } catch (InterruptedException e) {
                return;
            }
            if ((i + 1) % controllers.size() == 0) {
                pause = Math.min(MAX_PAUSE_MS, pause * 2);
            }
        }
    }

    private static String describe(Exception e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.security.cert.CertificateException) {
                return cause.getMessage();
            }
        }
        return e instanceof IOException ? e.toString() : AetherException.describe(e);
    }

    private void session(String address) throws IOException, GeneralSecurityException {
        var dispatcher = new Dispatcher<Connection>();
        handler.register(dispatcher);
        var opened = ControllerConnector.open(address, identity.fingerprint(), options, dispatcher);
        var connection = opened.connection();
        var ended = new CompletableFuture<String>();
        connection.onClose(ended::complete);
        try (connection) {
            fence(opened.hello());
            var accepted = connection.request(new Handshake.Authenticate(identity.nodeId(), bootId, Protocol.MIN_VERSION, Protocol.MAX_VERSION,
                AetherVersion.current(), List.of(), identity.sign(opened.hello().nonce(), bootId)), Handshake.Authenticated.class).join();
            outbox.attach(connection);
            try {
                awaitDrained(connection);
                current = connection;
                var snapshot = handler.snapshot();
                handler.connected(snapshot, connection.request(snapshot, Handshake.SnapshotResult.class).join());
                LOG.info("Connected to controller {} at {} as '{}' (protocol {})", opened.hello().controllerId(), address, accepted.nodeName(), accepted.protocol());
                heartbeats(connection, Duration.ofSeconds(accepted.settings().statsIntervalSeconds()), ended);
            } finally {
                current = null;
                outbox.detach(connection);
            }
        }
        if (!closed) {
            LOG.warn("Connection to {} lost: {}. Servers keep running.", address, ended.getNow("closed"));
        }
    }

    /** Refuses a controller that has been replaced: its commands would contradict those of its successor. */
    private void fence(Handshake.Hello hello) throws IOException {
        long seen = Files.exists(epochFile) ? Json.read(Files.readString(epochFile), Long.class) : 0;
        if (hello.epoch() < seen) {
            throw new IOException("it leads with outdated epoch " + hello.epoch() + ", the current one is " + seen);
        }
        if (hello.epoch() > seen) {
            Files.writeString(epochFile, Json.write(hello.epoch()));
        }
    }

    /** Old events first: the snapshot describes the state after them. */
    private void awaitDrained(Connection connection) {
        long deadline = System.nanoTime() + DRAIN.toNanos();
        while (outbox.size() > 0 && connection.isOpen() && System.nanoTime() < deadline) {
            sleep(20);
        }
    }

    private void heartbeats(Connection connection, Duration interval, CompletableFuture<String> ended) {
        while (connection.isOpen() && !closed) {
            connection.sendDroppable(handler.heartbeat());
            try {
                ended.get(interval.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                // Time for the next one.
            } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
                return;
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw AetherException.conflict("interrupted");
        }
    }

    /** Waits briefly until pending events are delivered, for a clean shutdown. */
    void flush(Consumer<Integer> undelivered) {
        Supplier<Boolean> pending = () -> outbox.size() > 0 && current != null;
        for (int i = 0; i < 100 && pending.get(); i++) {
            sleep(20);
        }
        undelivered.accept(outbox.size());
    }

    @Override
    public void close() {
        closed = true;
        var connection = current;
        if (connection != null) {
            connection.close("agent is stopping");
        }
        if (thread != null) {
            thread.interrupt();
        }
    }
}
