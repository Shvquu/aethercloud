package cloud.aether.link;

import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(30)
class LinkClientTest {
    @TempDir
    Path directory;
    private final BlockingQueue<List<String>> seen = new LinkedBlockingQueue<>();

    private final class Plugin implements LinkClient.Handler {
        @Override
        public LinkMessages.Status status() {
            return new LinkMessages.Status(0, 100, null, null, 0, 0);
        }

        @Override
        public List<NodeMessages.PlayerSnapshot.Player> players() {
            return List.of();
        }

        @Override
        public void backendsChanged(Backends.Snapshot backends) {
            seen.add(backends.backends().stream().map(Backends.Backend::name).toList());
        }

        @Override
        public void command(String line) {
        }

        @Override
        public CompletableFuture<Void> kick(UUID player, String reason) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** What an agent does when a plugin connects: it sends what it knows and welcomes the plugin. */
    private static Connection agent(ServerSocket listener, Backends.Snapshot known) throws Exception {
        var connection = new Connection(listener.accept(), Connection.Options.DEFAULT);
        connection.start(connection, new Dispatcher<Connection>().onRequest(LinkMessages.Hello.class, (c, hello) -> {
            c.markAuthenticated();
            c.send(known);
            return new LinkMessages.Welcome(1, new LinkMessages.InstanceInfo("i1", "Proxy-1", "Proxy", "eu-1", false, Map.of()));
        }).onEvent(LinkMessages.Status.class, (c, m) -> { }).onEvent(NodeMessages.PlayerSnapshot.class, (c, m) -> { }));
        return connection;
    }

    private static Backends.Snapshot network(String... servers) {
        return new Backends.Snapshot(1, java.util.Arrays.stream(servers).map(name ->
            new Backends.Backend(name, name, "Lobby", "127.0.0.1", 25565, 0, 100, 0, false, "26.3")).toList(), List.of(), List.of());
    }

    @Test
    void remembersTheNetworkUntilARestartedAgentKnowsItAgain() throws Exception {
        var token = Files.writeString(directory.resolve("token"), "secret");
        try (var listener = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
             var client = LinkClient.fromEnvironment(Map.of(LinkMessages.ENV_ADDRESS, "127.0.0.1:" + listener.getLocalPort(),
                 LinkMessages.ENV_TOKEN_FILE, token.toString(), LinkMessages.ENV_INSTANCE, "i1"), "Velocity", new Plugin()).orElseThrow()) {
            client.start();
            try (var first = agent(listener, network("Lobby-1", "Lobby-2"))) {
                assertThat(seen.poll(10, TimeUnit.SECONDS)).containsExactly("Lobby-1", "Lobby-2");
            }
            // The controller has not told the new agent anything yet.
            try (var second = agent(listener, new Backends.View().snapshot())) {
                second.send(network("Lobby-2"));
                assertThat(seen.poll(10, TimeUnit.SECONDS)).as("never an empty network in between").containsExactly("Lobby-2");
            }
        }
    }
}
