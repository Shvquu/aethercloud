package cloud.aether.controller.network;

import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.controller.core.NodeEvents;
import cloud.aether.controller.core.NodeGateway;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.controller.security.NodeCredentials;
import cloud.aether.controller.security.TlsIdentity;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.Protocol;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.Handshake;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import javax.net.ssl.SSLServerSocket;

/**
 * Accepts TLS connections from node agents. A connection may only enroll or authenticate until the node has proved that
 * it holds the private key registered for its id; every other message on it is refused.
 */
public final class NodeServer implements NodeGateway, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(NodeServer.class);
    private static final Duration HANDSHAKE_TIMEOUT = Duration.ofSeconds(15);
    private static final int MAX_PENDING_HANDSHAKES = 256;

    /** State of one connection. {@code root} is set by a successful authentication and never changes afterwards. */
    private static final class Session {
        final Connection connection;
        final String nonce = Hashing.randomSecret(32);
        final CompletableFuture<Void> authenticated = new CompletableFuture<>();
        volatile Root root;
        volatile boolean attempted;

        Session(Connection connection) {
            this.connection = connection;
        }
    }

    /** Highest handled event per agent start. */
    private record Delivery(String bootId, AtomicLong lastSeen) {
    }

    private final TlsIdentity identity;
    private final RootRepository roots;
    private final String controllerId;
    private final Connection.Options options;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Delivery> deliveries = new ConcurrentHashMap<>();
    private final Semaphore handshakes = new Semaphore(MAX_PENDING_HANDSHAKES);
    private SSLServerSocket socket;
    private volatile NodeEvents events;
    private volatile long epoch;

    public NodeServer(TlsIdentity identity, RootRepository roots, String controllerId, Connection.Options options) {
        this.identity = identity;
        this.roots = roots;
        this.controllerId = controllerId;
        this.options = options;
    }

    /**
     * Starts accepting nodes. Only the leading controller does this.
     *
     * @param port 0 picks a free port
     */
    public synchronized void start(String bindAddress, int port, long leadershipEpoch, NodeEvents handler) throws IOException {
        events = handler;
        epoch = leadershipEpoch;
        socket = (SSLServerSocket) identity.context().getServerSocketFactory().createServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(InetAddress.getByName(bindAddress), port), 256);
        Thread.ofVirtual().name("aether-node-accept").start(this::acceptLoop);
        LOG.info("Accepting nodes on {}:{}, TLS fingerprint {}", bindAddress, port(), identity.fingerprint());
    }

    public synchronized int port() {
        return socket.getLocalPort();
    }

    private void acceptLoop() {
        var dispatcher = dispatcher();
        while (!socket.isClosed()) {
            try {
                var client = socket.accept();
                if (!handshakes.tryAcquire()) {
                    LOG.warn("Too many unauthenticated connections; refused {}", client.getInetAddress());
                    client.close();
                    continue;
                }
                open(client, dispatcher);
            } catch (SocketException e) {
                if (!socket.isClosed()) {
                    LOG.warn("Accepting a node failed: {}", e.getMessage());
                }
            } catch (IOException e) {
                LOG.warn("Accepting a node failed: {}", e.getMessage());
            }
        }
    }

    private void open(Socket client, Dispatcher<Session> dispatcher) {
        Connection connection;
        try {
            connection = new Connection(client, options);
        } catch (IOException e) {
            handshakes.release();
            LOG.debug("Connection from {} failed", client.getInetAddress(), e);
            return;
        }
        var session = new Session(connection);
        // Frees the slot on success, on failure and on silence.
        session.authenticated.orTimeout(HANDSHAKE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).whenComplete((ok, error) -> {
            handshakes.release();
            if (error != null) {
                connection.close("not authenticated in time");
            }
        });
        connection.onClose(reason -> closed(session, reason));
        connection.start(session, dispatcher);
        connection.send(new Handshake.Hello(controllerId, epoch, session.nonce, Protocol.MIN_VERSION, Protocol.MAX_VERSION, AetherVersion.current()));
    }

    private void closed(Session session, String reason) {
        session.authenticated.completeExceptionally(new IOException(reason));
        var root = session.root;
        if (root == null) {
            LOG.debug("Unauthenticated connection from {} closed: {}", session.connection.remoteAddress(), reason);
        } else if (sessions.remove(root.node().id(), session)) {
            events.onDisconnect(root, reason);
        }
    }

    // ---- handshake -----------------------------------------------------------------------------------------------

    private Dispatcher<Session> dispatcher() {
        var dispatcher = new Dispatcher<Session>()
            .onRequest(Handshake.Enroll.class, this::enroll)
            .onRequest(Handshake.Authenticate.class, this::authenticate)
            .onRequest(Handshake.NodeSnapshot.class, this::snapshot)
            .onRequest(NodeMessages.TemplateFetch.class, (s, m) -> events.onTemplateFetch(require(s), m))
            .onRequest(NodeMessages.CloudCall.class, (s, m) -> events.onCloudCall(require(s), m));
        event(dispatcher, NodeMessages.Heartbeat.class, (r, m) -> events.onHeartbeat(r, m));
        event(dispatcher, NodeMessages.InstanceStateChanged.class, (r, m) -> events.onInstanceState(r, m));
        event(dispatcher, NodeMessages.InstanceOutput.class, (r, m) -> events.onOutput(r, m));
        event(dispatcher, NodeMessages.PlayerEvent.class, (r, m) -> events.onPlayer(r, m));
        event(dispatcher, NodeMessages.PlayerSnapshot.class, (r, m) -> events.onPlayers(r, m));
        event(dispatcher, NodeMessages.CloudMessage.class, (r, m) -> events.onCloudMessage(r, m));
        event(dispatcher, NodeMessages.BackupFinished.class, (r, m) -> events.onBackupFinished(r, m));
        event(dispatcher, NodeMessages.BackupRestored.class, (r, m) -> events.onBackupRestored(r, m));
        event(dispatcher, Backends.Resync.class, (r, m) -> events.onBackendsResync(r));
        return dispatcher;
    }

    private static <T> void event(Dispatcher<Session> dispatcher, Class<T> type, BiConsumer<Root, T> handler) {
        dispatcher.onEvent(type, (session, message) -> handler.accept(require(session), message));
    }

    private static Root require(Session session) {
        var root = session.root;
        if (root == null) {
            session.connection.close("message before authentication");
            throw new AetherException(ErrorCode.UNAUTHENTICATED, "Authenticate first");
        }
        return root;
    }

    /** One attempt per connection makes guessing pointless. */
    private static void attempt(Session session) {
        synchronized (session) {
            if (session.attempted) {
                session.connection.close("repeated authentication attempt");
                throw new AetherException(ErrorCode.UNAUTHENTICATED, "Only one attempt per connection");
            }
            session.attempted = true;
        }
    }

    private Handshake.Enrolled enroll(Session session, Handshake.Enroll request) {
        attempt(session);
        try {
            NodeCredentials.parsePublicKey(request.publicKey());
        } catch (GeneralSecurityException e) {
            throw AetherException.invalid("publicKey must be an Ed25519 key");
        }
        var secret = request.token() == null ? "" : request.token().substring(request.token().lastIndexOf('.') + 1);
        var root = roots.enroll(Hashing.sha256Hex(secret), request.publicKey()).orElseThrow(() -> {
            LOG.warn("Refused enrollment from {}: unknown or expired token", session.connection.remoteAddress());
            return new AetherException(ErrorCode.UNAUTHENTICATED, "The enrollment token is unknown, expired or already used");
        });
        disconnect(root.node().id(), "the node was enrolled again");
        LOG.info("Enrolled node {} from {}", root.name(), session.connection.remoteAddress());
        return new Handshake.Enrolled(root.node().id(), root.id(), root.name());
    }

    private Handshake.Authenticated authenticate(Session session, Handshake.Authenticate request) {
        attempt(session);
        var root = request.nodeId() == null ? null : roots.findByNode(request.nodeId()).orElse(null);
        // The same answer for unknown nodes and wrong keys.
        if (root == null || root.node().publicKey() == null || !NodeCredentials.verify(root.node().publicKey(), session.nonce, request.nodeId(),
            request.bootId(), identity.fingerprint(), request.signature())) {
            LOG.warn("Refused node '{}' from {}: authentication failed", request.nodeId(), session.connection.remoteAddress());
            throw new AetherException(ErrorCode.UNAUTHENTICATED, "Authentication failed");
        }
        int version = Protocol.negotiate(request.minProtocol(), request.maxProtocol());
        var delivery = deliveries.compute(root.node().id(), (id, known) -> known != null && known.bootId().equals(request.bootId()) ? known
            : new Delivery(request.bootId(), new AtomicLong()));
        // The old connection must be gone before this one handles events, or they could overtake each other.
        var previous = sessions.remove(root.node().id());
        if (previous != null) {
            previous.connection.close("replaced by a new connection");
            events.onDisconnect(root, "replaced by a new connection");
        }
        session.connection.deduplicate(delivery.lastSeen());
        session.connection.markAuthenticated();
        session.root = root;
        sessions.put(root.node().id(), session);
        session.authenticated.complete(null);
        roots.nodeConnected(root.node().id(), request.agentVersion(), version);
        return new Handshake.Authenticated(version, root.name(), root.id(), events.settings());
    }

    private Handshake.SnapshotResult snapshot(Session session, Handshake.NodeSnapshot snapshot) {
        return events.onSnapshot(require(session), snapshot, session.connection.remoteAddress());
    }

    // ---- gateway -------------------------------------------------------------------------------------------------

    @Override
    public boolean isConnected(String nodeId) {
        return sessions.containsKey(nodeId);
    }

    @Override
    public <T> CompletableFuture<T> request(String nodeId, Object message, Class<T> responseType, Duration timeout) {
        var session = sessions.get(nodeId);
        return session == null ? CompletableFuture.failedFuture(new AetherException(ErrorCode.NODE_UNAVAILABLE, "The node is not connected"))
            : session.connection.request(message, responseType, timeout);
    }

    @Override
    public boolean send(String nodeId, Object message) {
        var session = sessions.get(nodeId);
        return session != null && session.connection.send(message);
    }

    @Override
    public void disconnect(String nodeId, String reason) {
        var session = sessions.get(nodeId);
        if (session != null) {
            session.connection.close(reason);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (socket != null) {
            socket.close();
        }
        sessions.values().forEach(s -> s.connection.close("controller is shutting down"));
    }
}
