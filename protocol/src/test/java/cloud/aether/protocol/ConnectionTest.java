package cloud.aether.protocol;

import cloud.aether.api.model.ProxySpec;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.NodeMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(20)
class ConnectionTest {
    private static final Connection.Options FAST = new Connection.Options(Duration.ofMillis(100), Duration.ofSeconds(2), Duration.ofSeconds(2));
    /** For tests that are not about timeouts: a busy machine may stop for longer than {@link #FAST} allows. */
    private static final Connection.Options PATIENT = new Connection.Options(Duration.ofMillis(100), Duration.ofSeconds(15), Duration.ofSeconds(15));
    private ServerSocket listener;
    private final List<AutoCloseable> resources = new ArrayList<>();

    @BeforeEach
    void listen() throws Exception {
        listener = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        resources.add(listener);
    }

    @AfterEach
    void cleanUp() throws Exception {
        for (var resource : resources) {
            resource.close();
        }
    }

    private Connection[] pair(Connection.Options options, Dispatcher<String> server) throws Exception {
        var socket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
        var a = new Connection(socket, options);
        var b = new Connection(listener.accept(), options);
        resources.add(a);
        resources.add(b);
        a.start("client", new Dispatcher<>());
        b.start("server", server);
        return new Connection[] {a, b};
    }

    @Test
    void correlatesConcurrentRequestsAndTransportsErrors() throws Exception {
        var pair = pair(PATIENT, new Dispatcher<String>()
            .onRequest(NodeMessages.FetchLogs.class, (c, m) -> {
                if (m.lines() < 0) {
                    throw AetherException.notFound("Instance", m.instanceId());
                }
                sleep(50 - m.lines());
                return new NodeMessages.FetchLogs(m.instanceId() + "!", m.lines());
            }));
        var answers = new ArrayList<CompletableFuture<NodeMessages.FetchLogs>>();
        for (int i = 0; i < 50; i++) {
            answers.add(pair[0].request(new NodeMessages.FetchLogs("i" + i, i), NodeMessages.FetchLogs.class));
        }
        for (int i = 0; i < 50; i++) {
            assertThat(answers.get(i).get(15, TimeUnit.SECONDS)).isEqualTo(new NodeMessages.FetchLogs("i" + i + "!", i));
        }
        assertThatThrownBy(() -> pair[0].request(new NodeMessages.FetchLogs("x", -1), NodeMessages.FetchLogs.class).join())
            .hasRootCauseInstanceOf(AetherException.class).hasMessageContaining("'x' does not exist");
        assertThatThrownBy(() -> pair[0].request(new NodeMessages.ListProcesses(), Void.class).join())
            .cause().extracting(e -> ((AetherException) e).code()).isEqualTo(ErrorCode.UNSUPPORTED);
    }

    @Test
    void pingsKeepAnIdleConnectionOpenAndSilenceClosesIt() throws Exception {
        var pair = pair(FAST, new Dispatcher<>());
        Thread.sleep(3000);
        assertThat(pair[0].isOpen()).isTrue();

        var silent = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
        resources.add(silent);
        var connection = new Connection(listener.accept(), FAST);
        var reason = new CompletableFuture<String>();
        connection.onClose(reason::complete);
        connection.start("server", new Dispatcher<>());
        assertThat(reason.get(5, TimeUnit.SECONDS)).contains("no traffic");
    }

    @Test
    void refusesOversizedFramesBeforeAuthentication() throws Exception {
        var socket = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
        resources.add(socket);
        var connection = new Connection(listener.accept(), PATIENT);
        var reason = new CompletableFuture<String>();
        connection.onClose(reason::complete);
        connection.start("server", new Dispatcher<>());
        new DataOutputStream(socket.getOutputStream()).writeInt(Protocol.MAX_FRAME);
        assertThat(reason.get(5, TimeUnit.SECONDS)).contains("protocol violation");
    }

    @Test
    void outboxDeliversInOrderAcrossReconnects() throws Exception {
        var outbox = new Outbox(100);
        outbox.publish(new NodeMessages.InstanceOutput("before", List.of()));
        var received = new CopyOnWriteArrayList<String>();
        var latch = new CountDownLatch(3);
        var dispatcher = new Dispatcher<String>().onEvent(NodeMessages.InstanceOutput.class, (c, m) -> {
            received.add(m.instanceId());
            latch.countDown();
        });
        var first = pair(PATIENT, dispatcher);
        outbox.attach(first[0]);
        outbox.publish(new NodeMessages.InstanceOutput("during", List.of()));
        await(() -> outbox.size() == 0);
        outbox.detach(first[0]);
        first[0].close();
        outbox.publish(new NodeMessages.InstanceOutput("offline", List.of()));
        assertThat(outbox.size()).isEqualTo(1);
        outbox.attach(pair(PATIENT, dispatcher)[0]);
        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(received).containsExactly("before", "during", "offline");
        await(() -> outbox.size() == 0);
    }

    @Test
    void negotiatesTheHighestCommonVersion() {
        assertThat(Protocol.negotiate(1, 9)).isEqualTo(Protocol.MAX_VERSION);
        assertThatThrownBy(() -> Protocol.negotiate(Protocol.MAX_VERSION + 1, 9)).hasMessageContaining("No common protocol version");
    }

    @Test
    void backendDeltasReproduceTheSnapshot() {
        var a = new Backends.Backend("a", "Lobby-1", "Lobby", "h", 1, 0, 10, 0, false, "26.3");
        var b = new Backends.Backend("b", "Lobby-2", "Lobby", "h", 2, 0, 10, 0, false, "26.3");
        var b2 = new Backends.Backend("b", "Lobby-2", "Lobby", "h", 2, 5, 10, 0, true, "26.3");
        var from = new Backends.Snapshot(1, List.of(a, b), List.of(), null);
        var to = new Backends.Snapshot(2, List.of(b2), List.of(), null);
        var view = new Backends.View();
        view.apply(from);
        assertThat(view.apply(Backends.diff(from, to))).isTrue();
        assertThat(view.snapshot()).isEqualTo(to);
        assertThat(view.apply(Backends.diff(from, to))).isFalse();
        assertThat(Backends.diff(to, new Backends.Snapshot(3, List.of(b2), List.of(), null))).isNull();
        var look = new ProxySpec(null, List.of(new ProxySpec.Motd("Hello", null, null, null)), null);
        var changed = new Backends.Snapshot(3, List.of(b2), List.of(), null, List.of(new Backends.ProxyGroup("Proxy", look, true, true, Map.of("maintenance", "Later"))));
        assertThat(view.apply(Json.read(Json.write(Backends.diff(to, changed)), Backends.Delta.class))).isTrue();
        assertThat(view.snapshot()).isEqualTo(changed);
    }

    private static void await(java.util.function.BooleanSupplier condition) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).isLessThan(end);
            sleep(10);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(Math.max(0, millis));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
