package cloud.aether.e2e;

import cloud.aether.link.LinkClient;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Behaves like a Paper server or a Velocity proxy towards the node: listens on the configured port, speaks through the real
 * plugin client, and obeys console commands. {@code join <name>}, {@code quit <name>} and {@code crash} simulate events.
 */
public final class FakeServer {
    private FakeServer() {
    }

    public static void main(String[] args) throws Exception {
        if (Boolean.getBoolean("paperclip.patchonly")) {
            return;
        }
        boolean proxy = Files.exists(Path.of("velocity.toml"));
        int port = proxy ? velocityPort() : paperPort();
        var players = new ConcurrentHashMap<UUID, NodeMessages.PlayerSnapshot.Player>();
        var link = LinkClient.fromEnvironment(System.getenv(), "fake", new LinkClient.Handler() {
            @Override
            public LinkMessages.Status status() {
                return new LinkMessages.Status(players.size(), 100, proxy ? null : 20.0, proxy ? null : 3.0, 64, 512);
            }

            @Override
            public List<NodeMessages.PlayerSnapshot.Player> players() {
                return List.copyOf(players.values());
            }

            @Override
            public void message(NodeMessages.CloudMessage message) {
                System.out.println("message " + message.channel() + " " + message.payload());
            }

            @Override
            public void command(String line) {
                execute(line, players, null);
            }

            @Override
            public CompletableFuture<Void> kick(UUID player, String reason) {
                System.out.println("kick " + players.get(player).name() + " " + reason);
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletableFuture<Void> send(UUID player, String server) {
                System.out.println("send " + players.get(player).name() + " to " + server);
                return CompletableFuture.completedFuture(null);
            }
        }).orElseThrow();
        link.start();
        if (Files.exists(Path.of("never-ready"))) {
            Thread.sleep(600_000);
        }
        try (var socket = new ServerSocket(port)) {
            System.out.println("Listening on " + socket.getLocalPort());
            while (!link.isConnected()) {
                Thread.sleep(10);
            }
            link.ready();
            var in = new BufferedReader(new InputStreamReader(System.in));
            for (String line; (line = in.readLine()) != null; ) {
                execute(line, players, link);
            }
            Thread.sleep(600_000);
        }
    }

    private static void execute(String line, Map<UUID, NodeMessages.PlayerSnapshot.Player> players, LinkClient link) {
        var words = line.split(" ");
        switch (words[0]) {
            case "stop", "shutdown" -> {
                System.out.println("Stopping server");
                if (link != null) {
                    link.close(Duration.ofSeconds(1));
                }
                Runtime.getRuntime().exit(0);
            }
            case "crash" -> Runtime.getRuntime().halt(7);
            case "join" -> {
                var uuid = UUID.nameUUIDFromBytes(words[1].getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var server = words.length > 2 ? words[2] : null;
                players.put(uuid, new NodeMessages.PlayerSnapshot.Player(uuid, words[1], server));
                link.player(NodeMessages.PlayerEvent.Action.JOIN, uuid, words[1], server);
            }
            case "quit" -> {
                var uuid = UUID.nameUUIDFromBytes(words[1].getBytes(java.nio.charset.StandardCharsets.UTF_8));
                players.remove(uuid);
                link.player(NodeMessages.PlayerEvent.Action.QUIT, uuid, words[1], null);
            }
            case "backends" -> link.backends().backends().forEach(b -> System.out.println("backend " + b.name() + " " + b.host() + ":" + b.port()));
            case "publish" -> link.publish(words[1], words[2], null, cloud.aether.common.util.Json.tree(words[3]));
            default -> System.out.println("unknown command " + line);
        }
    }

    private static int paperPort() throws Exception {
        var properties = new Properties();
        try (var in = Files.newInputStream(Path.of("server.properties"))) {
            properties.load(in);
        }
        return Integer.parseInt(properties.getProperty("server-port"));
    }

    private static int velocityPort() throws Exception {
        return Files.readAllLines(Path.of("velocity.toml")).stream().filter(l -> l.startsWith("bind"))
            .map(l -> Integer.parseInt(l.replaceAll(".*:(\\d+)\"", "$1"))).findFirst().orElseThrow();
    }
}
