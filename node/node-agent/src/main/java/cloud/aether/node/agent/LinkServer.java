package cloud.aether.node.agent;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.Protocol;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Loopback endpoint for the AETHER plugins inside managed processes. Each process proves its identity with a secret only
 * its instance directory's owner can read, and can only speak for its own instance.
 */
final class LinkServer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(LinkServer.class);

    /** Decides about and reacts to what plugins send. */
    interface Handler {
        /** The instance's secret, or null when it is not managed here. */
        String token(String instanceId);

        LinkMessages.InstanceInfo info(String instanceId);

        void ready(String instanceId);

        void status(String instanceId, LinkMessages.Status status);

        void player(NodeMessages.PlayerEvent event);

        void players(NodeMessages.PlayerSnapshot snapshot);

        void message(NodeMessages.CloudMessage message);

        Backends.Snapshot backends();

        /** What a plugin asks of the controller. */
        CompletableFuture<NodeMessages.CloudResult> call(NodeMessages.CloudCall call);
    }

    /** Calls to the controller that one instance can have under way, so that a plugin cannot take the connection for itself. */
    private static final int MAX_CALLS = 32;

    private static final class Session {
        final Connection connection;
        final CompletableFuture<Void> authenticated = new CompletableFuture<>();
        final Semaphore calls = new Semaphore(MAX_CALLS);
        volatile String instanceId;

        Session(Connection connection) {
            this.connection = connection;
        }

        String require() {
            if (instanceId == null) {
                connection.close("message before authentication");
                throw new AetherException(ErrorCode.UNAUTHENTICATED, "Say hello first");
            }
            return instanceId;
        }
    }

    private final Handler handler;
    private final Connection.Options options;
    private final ServerSocket socket;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    /** @param portFile remembers the port, because running plugins reconnect to it after an agent restart */
    LinkServer(Handler handler, Connection.Options options, Path portFile) throws IOException {
        this.handler = handler;
        this.options = options;
        socket = new ServerSocket();
        socket.setReuseAddress(true);
        int preferred = Files.exists(portFile) ? Integer.parseInt(Files.readString(portFile).strip()) : 0;
        try {
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), preferred));
        } catch (IOException e) {
            LOG.warn("Port {} for plugins is taken; servers that are already running stay without integration until they restart", preferred);
            socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        }
        Files.writeString(portFile, String.valueOf(socket.getLocalPort()));
    }

    String address() {
        return InetAddress.getLoopbackAddress().getHostAddress() + ":" + socket.getLocalPort();
    }

    void start() {
        var dispatcher = new Dispatcher<Session>()
            .onRequest(LinkMessages.Hello.class, this::hello)
            .onRequest(LinkMessages.QueryServers.class, (s, m) -> {
                s.require();
                return handler.backends();
            })
            .onRequest(LinkMessages.CloudCall.class, this::call)
            .onEvent(LinkMessages.Ready.class, (s, m) -> handler.ready(s.require()))
            .onEvent(LinkMessages.Status.class, (s, m) -> handler.status(s.require(), m))
            .onEvent(NodeMessages.PlayerEvent.class, (s, m) -> handler.player(new NodeMessages.PlayerEvent(s.require(), m.action(), m.uuid(), m.name(),
                m.server(), m.at())))
            .onEvent(NodeMessages.PlayerSnapshot.class, (s, m) -> handler.players(new NodeMessages.PlayerSnapshot(s.require(), m.players())))
            .onEvent(NodeMessages.CloudMessage.class, (s, m) -> handler.message(new NodeMessages.CloudMessage(s.require(), m.channel(), m.targetGroup(),
                m.targetInstance(), m.payload())));
        Thread.ofVirtual().name("aether-link-accept").start(() -> {
            while (!socket.isClosed()) {
                try {
                    var connection = new Connection(socket.accept(), options);
                    var session = new Session(connection);
                    connection.onClose(reason -> {
                        if (session.instanceId != null && sessions.remove(session.instanceId, session)) {
                            LOG.debug("Plugin of {} disconnected: {}", session.instanceId, reason);
                        }
                    });
                    session.authenticated.orTimeout(10, TimeUnit.SECONDS).exceptionally(e -> {
                        connection.close("not authenticated in time");
                        return null;
                    });
                    connection.start(session, dispatcher);
                } catch (IOException e) {
                    if (!socket.isClosed()) {
                        LOG.warn("Accepting a plugin failed: {}", e.getMessage());
                    }
                }
            }
        });
    }

    private NodeMessages.CloudResult call(Session session, LinkMessages.CloudCall call) {
        var instanceId = session.require();
        if (!session.calls.tryAcquire()) {
            throw new AetherException(ErrorCode.RATE_LIMITED, "Too many calls at the same time");
        }
        try {
            return handler.call(new NodeMessages.CloudCall(instanceId, call.operation(), call.arguments())).join();
        } finally {
            session.calls.release();
        }
    }

    private LinkMessages.Welcome hello(Session session, LinkMessages.Hello hello) {
        var expected = hello.instanceId() == null ? null : handler.token(hello.instanceId());
        if (session.instanceId != null || expected == null || hello.token() == null || !Hashing.constantTimeEquals(expected, hello.token())) {
            session.connection.close("invalid credentials");
            throw new AetherException(ErrorCode.UNAUTHENTICATED, "Invalid instance credentials");
        }
        int version = Protocol.negotiate(hello.minProtocol(), hello.maxProtocol());
        session.connection.markAuthenticated();
        session.instanceId = hello.instanceId();
        session.authenticated.complete(null);
        var previous = sessions.put(hello.instanceId(), session);
        if (previous != null) {
            previous.connection.close("replaced by a new connection");
        }
        session.connection.send(handler.backends());
        LOG.debug("Plugin {} of {} ({}) connected", hello.pluginVersion(), hello.instanceId(), hello.platformVersion());
        return new LinkMessages.Welcome(version, handler.info(hello.instanceId()));
    }

    boolean isLinked(String instanceId) {
        return sessions.containsKey(instanceId);
    }

    boolean send(String instanceId, Object message) {
        var session = sessions.get(instanceId);
        return session != null && session.connection.send(message);
    }

    void broadcast(Object message) {
        sessions.values().forEach(s -> s.connection.send(message));
    }

    <T> CompletableFuture<T> request(String instanceId, Object message, Class<T> type) {
        var session = sessions.get(instanceId);
        return session == null ? CompletableFuture.failedFuture(new AetherException(ErrorCode.CONFLICT, "The AETHER plugin of this instance is not connected"))
            : session.connection.request(message, type);
    }

    void drop(String instanceId) {
        var session = sessions.remove(instanceId);
        if (session != null) {
            session.connection.close("instance ended");
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
        sessions.values().forEach(s -> s.connection.close("agent is stopping"));
    }
}
