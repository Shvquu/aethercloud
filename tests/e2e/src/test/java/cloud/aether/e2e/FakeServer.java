package cloud.aether.e2e;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.link.LinkClient;
import cloud.aether.link.PlayerChannel;
import cloud.aether.protocol.CloudCalls;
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
        var clients = new java.util.concurrent.atomic.AtomicReference<LinkClient>();
        var minecraft = proxy ? null : new Minecraft.Server(System.getenv(LinkMessages.ENV_NAME), forwardingSecret(), new Minecraft.Server.Listener() {
            @Override
            public void joined(UUID uuid, String name) {
                players.put(uuid, new NodeMessages.PlayerSnapshot.Player(uuid, name, null));
                clients.get().player(NodeMessages.PlayerEvent.Action.JOIN, uuid, name, null);
                System.out.println(name + " joined");
            }

            @Override
            public void left(UUID uuid, String name) {
                players.remove(uuid);
                clients.get().player(NodeMessages.PlayerEvent.Action.QUIT, uuid, name, null);
            }
        });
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
                execute(line, players, null, minecraft);
            }

            @Override
            public CompletableFuture<Void> stopping(String reason, int seconds) {
                if (minecraft == null || minecraft.names().isEmpty()) {
                    return CompletableFuture.completedFuture(null);
                }
                minecraft.names().forEach(name -> request(minecraft, name, new PlayerChannel(PlayerChannel.Action.LEAVE, "")));
                return CompletableFuture.runAsync(() -> { }, CompletableFuture.delayedExecutor(2, java.util.concurrent.TimeUnit.SECONDS));
            }

            @Override
            public CompletableFuture<Void> kick(UUID player, String reason) {
                System.out.println("kick " + players.get(player).name() + " " + reason);
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletableFuture<Void> sendToGroup(UUID player, String group, String server) {
                System.out.println("send " + players.get(player).name() + " to group " + group + " such as " + server);
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public void show(List<UUID> receivers, PlayerMessage message) {
                receivers.forEach(player -> System.out.println("show " + players.get(player).name() + " " + message.chat()));
            }

            @Override
            public CompletableFuture<Void> send(UUID player, String server) {
                System.out.println("send " + players.get(player).name() + " to " + server);
                return CompletableFuture.completedFuture(null);
            }
        }).orElseThrow();
        clients.set(link);
        link.start();
        if (Files.exists(Path.of("never-ready"))) {
            Thread.sleep(600_000);
        }
        try (var socket = new ServerSocket(port)) {
            System.out.println("Listening on " + socket.getLocalPort());
            while (!link.isConnected()) {
                Thread.sleep(10);
            }
            if (minecraft != null) {
                Thread.ofPlatform().daemon().start(() -> minecraft.run(socket));
            }
            link.ready();
            var in = new BufferedReader(new InputStreamReader(System.in));
            for (String line; (line = in.readLine()) != null; ) {
                execute(line, players, link, minecraft);
            }
            Thread.sleep(600_000);
        }
    }

    private static void answer(CompletableFuture<?> call) {
        call.whenComplete((result, error) -> System.out.println("answer " + (error == null ? result : cloud.aether.common.AetherException.describe(error))));
    }

    private static void request(Minecraft.Server minecraft, String player, PlayerChannel request) {
        try {
            minecraft.pluginMessage(player, PlayerChannel.ID, request.encode());
        } catch (java.io.IOException e) {
            System.out.println("request failed: " + e);
        }
    }

    private static String forwardingSecret() throws Exception {
        return Files.readAllLines(Path.of("config/paper-global.yml")).stream().filter(l -> l.strip().startsWith("secret:"))
            .map(l -> l.substring(l.indexOf(':') + 1).strip().replace("\"", "")).findFirst().orElseThrow();
    }

    private static void execute(String line, Map<UUID, NodeMessages.PlayerSnapshot.Player> players, LinkClient link, Minecraft.Server minecraft) {
        var words = line.split(" ");
        switch (words[0]) {
            case "stop", "shutdown" -> {
                System.out.println("Stopping server");
                if (link != null) {
                    link.close(Duration.ofSeconds(1));
                }
                Runtime.getRuntime().exit(0);
            }
            case "save-off" -> System.out.println("[12:00:00 INFO]: Automatic saving is now disabled");
            case "save-on" -> System.out.println("[12:00:00 INFO]: Automatic saving is now enabled");
            case "save-all" -> Thread.ofPlatform().daemon().start(() -> save());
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
            case "move" -> request(minecraft, words[1], new PlayerChannel(PlayerChannel.Action.valueOf(words[2]), words[3]));
            case "remove" -> {
                try {
                    minecraft.kick(words[1], "You broke a rule");
                } catch (java.io.IOException e) {
                    System.out.println("kick failed: " + e);
                }
            }
            case "backends" -> link.backends().backends().forEach(b -> System.out.println("backend " + b.name() + " " + b.host() + ":" + b.port()));
            // PlayerAPI, ServerAPI and GroupAPI as plugins use them.
            case "groups" -> answer(new CloudCalls(link::call).groups().list().thenApply(all -> all.stream().map(GroupSpec::name).toList()));
            case "minimum" -> answer(new CloudCalls(link::call).groups().edit(words[1], group -> group.instances(Integer.parseInt(words[2]), 6))
                .thenApply(group -> group.name() + " " + group.minServers()));
            case "tell" -> answer(new CloudCalls(link::call).players().broadcast(PlayerMessage.chat(words[1])));
            case "transfer" -> answer(new CloudCalls(link::call).players().sendToGroup(words[1], words[2]).thenApply(done -> "transferred"));
            case "publish" -> link.publish(words[1], words[2], null, cloud.aether.common.util.Json.tree(words[3]));
            default -> System.out.println("unknown command " + line);
        }
    }

    /** Writes the world as it is now. A file named {@code hold-save} makes it take as long as the test wants. */
    private static void save() {
        try {
            System.out.println("[12:00:00 INFO]: Saving the game (this may take a moment!)");
            System.out.println("[12:00:00 INFO]: <Bob> Saved the game");
            System.out.println("[12:00:00 INFO]: [Not Secure] <Bob> System chat: Saved the game");
            while (Files.exists(Path.of("hold-save"))) {
                Thread.sleep(20);
            }
            Files.createDirectories(Path.of("world"));
            Files.writeString(Path.of("world/saved.txt"), "saved");
            // As Paper writes it since 26.3. The answers to save-off and save-on are those of older versions.
            System.out.println("[12:00:00 INFO]: System chat: Saved the game");
        } catch (java.io.IOException | InterruptedException e) {
            System.out.println("save failed: " + e);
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
