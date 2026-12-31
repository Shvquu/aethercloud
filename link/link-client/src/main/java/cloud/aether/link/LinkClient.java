package cloud.aether.link;

import cloud.aether.api.model.PlayerMessage;
import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.ErrorCode;
import cloud.aether.protocol.CloudCalls;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.Outbox;
import cloud.aether.protocol.Protocol;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * Connection of a plugin to the node agent on the same machine. All work happens on virtual threads; no method blocks the
 * caller, so it is safe to use from a server's main thread. The connection is re-established when the agent restarts.
 */
public final class LinkClient implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(LinkClient.class);
    private static final Duration STATUS_INTERVAL = Duration.ofSeconds(2);
    private static final int SNAPSHOT_EVERY = 15;
    /** More than this at a time wait here, so that a plugin that loops over all players does not run into the limit of the node. */
    private static final int MAX_CALLS = 16;
    /** Longer than any operation of the controller, whose answer says more than a timeout. */
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(100);

    /** What the node may ask of the plugin. Called on threads of the client, never on the server's main thread. */
    public interface Handler {
        LinkMessages.Status status();

        List<NodeMessages.PlayerSnapshot.Player> players();

        default void connected(LinkMessages.InstanceInfo instance) {
        }

        default void instanceChanged(LinkMessages.InstanceInfo instance) {
        }

        default void backendsChanged(Backends.Snapshot backends) {
        }

        /** The server will be told to stop when the result completes, or after a few seconds at the latest. */
        default CompletableFuture<Void> stopping(String reason, int seconds) {
            return CompletableFuture.completedFuture(null);
        }

        default void message(NodeMessages.CloudMessage message) {
        }

        void command(String line);

        CompletableFuture<Void> kick(UUID player, String reason);

        default CompletableFuture<Void> send(UUID player, String server) {
            return CompletableFuture.failedFuture(new AetherException(ErrorCode.UNSUPPORTED, "Only proxies can send players to servers"));
        }

        /** @param server what the controller would choose, for proxies that do not choose themselves */
        default CompletableFuture<Void> sendToGroup(UUID player, String group, String server) {
            return send(player, server);
        }

        /** Players who are not here are left out. */
        default void show(List<UUID> players, PlayerMessage message) {
            throw new AetherException(ErrorCode.UNSUPPORTED, "This server cannot show messages");
        }
    }

    private final String host;
    private final int port;
    private final Path tokenFile;
    private final String instanceId;
    private final String platformVersion;
    private final Handler handler;
    private final Backends.View backends = new Backends.View();
    private final Outbox outbox = new Outbox(5_000);
    private final ExecutorService callers = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-call-", 0).factory());
    private final Semaphore calls = new Semaphore(MAX_CALLS);
    private volatile LinkMessages.InstanceInfo instance;
    private volatile Connection current;
    private volatile boolean welcomed;
    private volatile boolean ready;
    private volatile boolean closed;
    private volatile Thread thread;

    private LinkClient(String address, Path tokenFile, String instanceId, String platformVersion, Handler handler) {
        int colon = address.lastIndexOf(':');
        this.host = address.substring(0, colon);
        this.port = Integer.parseInt(address.substring(colon + 1));
        this.tokenFile = tokenFile;
        this.instanceId = instanceId;
        this.platformVersion = platformVersion;
        this.handler = handler;
    }

    /** Creates a client if the process was started by an AETHER node, which passes the address and credentials. */
    public static Optional<LinkClient> fromEnvironment(Map<String, String> environment, String platformVersion, Handler handler) {
        var address = environment.get(LinkMessages.ENV_ADDRESS);
        var token = environment.get(LinkMessages.ENV_TOKEN_FILE);
        var id = environment.get(LinkMessages.ENV_INSTANCE);
        if (address == null || token == null || id == null) {
            return Optional.empty();
        }
        var client = new LinkClient(address, Path.of(token), id, platformVersion, handler);
        client.instance = new LinkMessages.InstanceInfo(id, environment.getOrDefault(LinkMessages.ENV_NAME, id),
            environment.getOrDefault(LinkMessages.ENV_GROUP, ""), environment.getOrDefault(LinkMessages.ENV_NODE, ""), false, Map.of());
        return Optional.of(client);
    }

    public void start() {
        thread = Thread.ofVirtual().name("aether-link").start(this::run);
    }

    public boolean isConnected() {
        return current != null;
    }

    /** Identity of this instance. Attributes and maintenance are known after the first connection. */
    public LinkMessages.InstanceInfo instance() {
        return instance;
    }

    /** Last known view of the network. It stays available while the node or the controller is away. */
    public Backends.Snapshot backends() {
        return backends.snapshot();
    }

    /** Announces that the server accepts players. */
    public void ready() {
        ready = true;
        var connection = current;
        if (connection != null) {
            connection.send(new LinkMessages.Ready());
        }
    }

    public void player(NodeMessages.PlayerEvent.Action action, UUID uuid, String name, String server) {
        outbox.publish(new NodeMessages.PlayerEvent(instanceId, action, uuid, name, server, Instant.now()));
    }

    /** Sends a message to plugins on other instances. Returns false while the node is not reachable. */
    public boolean publish(String channel, String targetGroup, String targetInstance, JsonNode payload) {
        var connection = current;
        return connection != null && connection.send(new NodeMessages.CloudMessage(instanceId, channel, targetGroup, targetInstance, payload));
    }

    /**
     * Asks the controller for something on behalf of a plugin, see {@link CloudCalls}. The result completes on a thread of its own, which
     * plugins may block without holding up the connection.
     */
    public CompletableFuture<JsonNode> call(String operation, JsonNode arguments) {
        return CompletableFuture.supplyAsync(() -> {
            calls.acquireUninterruptibly();
            try {
                var connection = current;
                if (connection == null) {
                    throw new AetherException(ErrorCode.NODE_UNAVAILABLE, "The node agent is not reachable at the moment");
                }
                return connection.request(new LinkMessages.CloudCall(operation, arguments), NodeMessages.CloudResult.class, CALL_TIMEOUT).join().value();
            } finally {
                calls.release();
            }
        }, callers);
    }

    private void run() {
        long pause = 250;
        while (!closed) {
            try {
                session();
                pause = 250;
            } catch (IOException | RuntimeException e) {
                LOG.debug("Node agent: {}", AetherException.describe(e));
            }
            try {
                Thread.sleep(pause);
            } catch (InterruptedException e) {
                return;
            }
            pause = Math.min(5000, pause * 2);
        }
    }

    private void session() throws IOException {
        var socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), 3000);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        try (var connection = new Connection(socket, Connection.Options.DEFAULT)) {
            var ended = new CompletableFuture<String>();
            connection.onClose(ended::complete);
            connection.markAuthenticated();
            connection.start(connection, dispatcher());
            var token = Files.readString(tokenFile).strip();
            var welcome = connection.request(new LinkMessages.Hello(instanceId, token, Protocol.MIN_VERSION, Protocol.MAX_VERSION, AetherVersion.current(),
                platformVersion), LinkMessages.Welcome.class).join();
            boolean first = !welcomed;
            welcomed = true;
            instance = welcome.instance();
            outbox.attach(connection);
            current = connection;
            try {
                if (ready) {
                    connection.send(new LinkMessages.Ready());
                }
                if (first) {
                    LOG.info("Connected to AETHER as {} (group {}) on node {}", instance.name(), instance.group(), instance.node());
                    handler.connected(instance);
                } else {
                    handler.instanceChanged(instance);
                }
                report(connection, ended);
            } finally {
                current = null;
                outbox.detach(connection);
            }
        }
    }

    private void report(Connection connection, CompletableFuture<String> ended) {
        for (int round = 0; connection.isOpen() && !closed; round++) {
            connection.send(handler.status());
            if (round % SNAPSHOT_EVERY == 0) {
                connection.send(new NodeMessages.PlayerSnapshot(instanceId, handler.players()));
            }
            try {
                ended.get(STATUS_INTERVAL.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                // Time for the next report.
            } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
                return;
            }
        }
    }

    private Dispatcher<Connection> dispatcher() {
        return new Dispatcher<Connection>()
            .onEvent(Backends.Snapshot.class, (c, m) -> accept(m))
            .onEvent(Backends.Delta.class, (c, m) -> {
                if (backends.apply(m)) {
                    handler.backendsChanged(backends.snapshot());
                } else {
                    resync(c);
                }
            })
            .onEvent(LinkMessages.InstanceInfo.class, (c, m) -> {
                instance = m;
                handler.instanceChanged(m);
            })
            .onRequest(LinkMessages.StopNotice.class, (c, m) -> handler.stopping(m.reason(), m.seconds()))
            .onEvent(LinkMessages.Command.class, (c, m) -> handler.command(m.command()))
            .onEvent(NodeMessages.CloudMessage.class, (c, m) -> handler.message(m))
            .onRequest(LinkMessages.SendPlayer.class, (c, m) -> m.group() == null ? handler.send(m.uuid(), m.server())
                : handler.sendToGroup(m.uuid(), m.group(), m.server()))
            .onRequest(LinkMessages.ShowMessage.class, (c, m) -> {
                handler.show(m.players(), m.message());
                return null;
            })
            .onRequest(LinkMessages.KickPlayer.class, (c, m) -> handler.kick(m.uuid(), m.reason()));
    }

    private void resync(Connection connection) {
        connection.request(new LinkMessages.QueryServers(), Backends.Snapshot.class).thenAccept(this::accept);
    }

    /** An agent that has just started knows no servers until the controller has answered. That does not mean that there are none. */
    private void accept(Backends.Snapshot snapshot) {
        if (snapshot.revision() >= 0) {
            backends.apply(snapshot);
            handler.backendsChanged(backends.snapshot());
        }
    }

    /** Waits up to {@code timeout} for pending player events and ends the connection. For the shutdown of a server only. */
    public void close(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        Supplier<Boolean> pending = () -> current != null && outbox.size() > 0 && System.nanoTime() < deadline;
        while (pending.get()) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        close();
    }

    @Override
    public void close() {
        closed = true;
        var connection = current;
        if (connection != null) {
            connection.close("plugin is disabled");
        }
        var worker = thread;
        if (worker != null) {
            worker.interrupt();
        }
    }
}
