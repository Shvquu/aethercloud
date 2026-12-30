package cloud.aether.controller.network;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.RootRequest;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.controller.security.TlsIdentity;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.Outbox;
import cloud.aether.protocol.Protocol;
import cloud.aether.protocol.message.Handshake;
import cloud.aether.protocol.message.NodeMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class NodeServerTest {
    private static final Connection.Options OPTIONS = new Connection.Options(Duration.ofMillis(200), Duration.ofSeconds(2), Duration.ofSeconds(5));

    @TempDir
    Path directory;
    private TestDatabase db;
    private TlsIdentity identity;
    private NodeServer server;
    private ControllerCore core;
    private final List<Connection> clients = new ArrayList<>();
    private KeyPair keys;

    /** Accepts any certificate; pinning is the node's job and tested there. */
    private static final class TrustAll implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    @BeforeEach
    void start() throws Exception {
        db = new TestDatabase();
        identity = TlsIdentity.loadOrCreate(directory.resolve("node.p12"), null);
        server = new NodeServer(identity, new RootRepository(db.database()), "ctl-1", OPTIONS);
        core = new ControllerCore(db.database(), server, new ControllerCore.Options(CoreConfig.defaults(), SecurityConfig.defaults(),
            new SecretBox(new byte[32]), identity.fingerprint(), "localhost:7420", directory), Clock.systemUTC());
        server.start("127.0.0.1", 0, 7, core.nodeEvents());
        keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    @AfterEach
    void stop() throws Exception {
        clients.forEach(Connection::close);
        server.close();
        core.close();
        db.close();
    }

    private record Client(Connection connection, Handshake.Hello hello) {
    }

    private Client connect() throws Exception {
        var context = SSLContext.getInstance("TLSv1.3");
        context.init(null, new TrustManager[] {new TrustAll()}, null);
        var socket = (SSLSocket) context.getSocketFactory().createSocket("127.0.0.1", server.port());
        var hello = new CompletableFuture<Handshake.Hello>();
        var connection = new Connection(socket, OPTIONS);
        clients.add(connection);
        connection.start("node", new Dispatcher<String>().onEvent(Handshake.Hello.class, (c, m) -> hello.complete(m)));
        return new Client(connection, hello.get(5, TimeUnit.SECONDS));
    }

    private String publicKey() {
        return Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
    }

    private Handshake.Authenticate signed(String nonce, String nodeId, String bootId) throws Exception {
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update(Protocol.authenticationPayload(nonce, nodeId, bootId, identity.fingerprint()));
        return new Handshake.Authenticate(nodeId, bootId, 1, 1, "test", List.of(), Base64.getEncoder().encodeToString(signer.sign()));
    }

    private String enroll() throws Exception {
        var token = core.roots().register(new RootRequest("eu-1", null, null, null, null, null, null, null, null, null, null, null, null)).token();
        return connect().connection().request(new Handshake.Enroll(token, publicKey()), Handshake.Enrolled.class).get(5, TimeUnit.SECONDS).nodeId();
    }

    private Connection join(String nodeId, String bootId) throws Exception {
        var client = connect();
        client.connection().markAuthenticated();
        client.connection().request(signed(client.hello().nonce(), nodeId, bootId), Handshake.Authenticated.class).get(5, TimeUnit.SECONDS);
        client.connection().request(new Handshake.NodeSnapshot("host", new HardwareInfo("Linux", "amd64", "cpu", 4, 8000, 50_000, "21"), List.of()),
            Handshake.SnapshotResult.class).get(5, TimeUnit.SECONDS);
        return client.connection();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("timed out").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    @Test
    void enrollsAuthenticatesAndAnnouncesNodes() throws Exception {
        var seen = new java.util.concurrent.CopyOnWriteArrayList<String>();
        core.events().subscribe("test", e -> seen.add(e.type()));
        var nodeId = enroll();
        var connection = join(nodeId, "boot-1");
        assertThat(server.isConnected(nodeId)).isTrue();
        var root = core.view().requireRoot("eu-1");
        assertThat(core.state().status(root)).isEqualTo(NodeStatus.ONLINE);
        assertThat(root.hardware().cpuCores()).isEqualTo(4);
        connection.close();
        await(() -> seen.contains(EventTypes.NODE_DISCONNECTED));
        assertThat(seen).contains(EventTypes.NODE_CONNECTED);
        assertThat(server.isConnected(nodeId)).isFalse();
    }

    @Test
    void enrollmentTokensWorkOnce() throws Exception {
        var token = core.roots().register(new RootRequest("eu-1", null, null, null, null, null, null, null, null, null, null, null, null)).token();
        connect().connection().request(new Handshake.Enroll(token, publicKey()), Handshake.Enrolled.class).join();
        var second = connect().connection();
        assertThatThrownBy(() -> second.request(new Handshake.Enroll(token, publicKey()), Handshake.Enrolled.class).join())
            .hasMessageContaining("already used");
        assertThatThrownBy(() -> connect().connection().request(new Handshake.Enroll("nonsense", publicKey()), Handshake.Enrolled.class).join())
            .hasMessageContaining("unknown");
    }

    @Test
    void refusesForeignKeysReplaysAndSecondAttempts() throws Exception {
        var nodeId = enroll();
        var first = connect();
        var valid = signed(first.hello().nonce(), nodeId, "boot");
        var other = connect();
        assertThatThrownBy(() -> other.connection().request(valid, Handshake.Authenticated.class).join())
            .as("signature of another connection").hasMessageContaining("Authentication failed");
        assertThatThrownBy(() -> other.connection().request(signed(other.hello().nonce(), nodeId, "boot"), Handshake.Authenticated.class).join())
            .as("second attempt").isInstanceOf(Exception.class);
        keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        assertThatThrownBy(() -> first.connection().request(signed(first.hello().nonce(), nodeId, "boot"), Handshake.Authenticated.class).join())
            .hasMessageContaining("Authentication failed");
        assertThat(server.isConnected(nodeId)).isFalse();
    }

    @Test
    void refusesEverythingBeforeAuthentication() throws Exception {
        var client = connect().connection();
        assertThatThrownBy(() -> client.request(new NodeMessages.TemplateFetch("lobby", 1, 0), NodeMessages.TemplateChunk.class).join())
            .isInstanceOf(Exception.class);
        await(() -> !client.isOpen());
        var second = connect().connection();
        second.send(new NodeMessages.InstanceStateChanged("srv_1", InstanceState.RUNNING, null, null, List.of(), Instant.now()));
        await(() -> !second.isOpen());
    }

    @Test
    void aNewConnectionReplacesTheOldOneAndRepeatedEventsCountOnce() throws Exception {
        var nodeId = enroll();
        var old = join(nodeId, "boot-1");
        var outbox = new Outbox(10);
        outbox.attach(old);
        outbox.publish(new NodeMessages.InstanceStateChanged("srv_unknown", InstanceState.RUNNING, null, null, List.of(), Instant.now()));
        await(() -> outbox.size() == 0);
        var replacement = join(nodeId, "boot-1");
        await(() -> !old.isOpen());
        assertThat(replacement.isOpen()).isTrue();
        assertThat(server.isConnected(nodeId)).isTrue();
        outbox.attach(replacement);
        outbox.publish(new NodeMessages.InstanceStateChanged("srv_unknown", InstanceState.RUNNING, null, null, List.of(), Instant.now()));
        await(() -> outbox.size() == 0);
    }
}
