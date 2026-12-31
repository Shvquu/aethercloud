package cloud.aether.e2e;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.TemplateRequest;
import cloud.aether.api.model.UpdateInstanceRequest;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.Instance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.node.ObjectNode;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Players on a real Velocity proxy with AETHER-Proxy: joining, moving, losing servers and proxies, maintenance. */
@Timeout(180)
class VelocityTest {
    @TempDir(cleanup = CleanupMode.NEVER)
    Path directory;
    private Cluster cluster;

    /** Version to class path. {@code AETHER_TEST_VELOCITY} is {@code <version>=<jar>,...}. */
    static Stream<Map.Entry<String, String>> proxies() {
        var found = new TreeMap<String, String>();
        System.getProperties().stringPropertyNames().stream().filter(n -> n.matches("velocity\\.\\d.*"))
            .forEach(n -> found.put(n.substring("velocity.".length()), System.getProperty(n)));
        for (var entry : System.getenv().getOrDefault("AETHER_TEST_VELOCITY", "").split(",")) {
            if (entry.contains("=")) {
                found.put(entry.substring(0, entry.indexOf('=')), entry.substring(entry.indexOf('=') + 1));
            }
        }
        org.junit.jupiter.api.Assumptions.assumeFalse(found.isEmpty(), "No Velocity proxy to test with, see DEVELOPMENT.md");
        return found.entrySet().stream();
    }

    @AfterEach
    void stop() throws Exception {
        if (cluster != null) {
            cluster.close();
        }
    }

    private Instance named(String name) {
        return cluster.core.instanceRepository().find(name).orElseThrow();
    }

    private List<Instance> running(String group) {
        return cluster.members(group).stream().filter(i -> i.state() == InstanceState.RUNNING).toList();
    }

    private void onGroup(Minecraft.Client client, String group) throws InterruptedException {
        cluster.await(() -> client.server() != null && client.server().startsWith(group.toLowerCase(java.util.Locale.ROOT)));
    }

    private void tracked(String player, String proxy, Minecraft.Client client) throws InterruptedException {
        cluster.await(() -> cluster.core.players().online().stream().anyMatch(p -> p.name().equals(player) && proxy.equals(p.proxyName())
            && client.server() != null && client.server().equalsIgnoreCase(p.serverName())));
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("proxies")
    void playersTravelThroughTheNetwork(Map.Entry<String, String> velocity) throws Exception {
        cluster = new Cluster(directory);
        Files.copy(Path.of(System.getProperty("aether.proxyPlugin")), Files.createDirectories(directory.resolve("plugins")).resolve("aether-proxy.jar"));
        var jar = directory.resolve("software/velocity-" + velocity.getKey() + ".jar");
        if (velocity.getValue().contains(File.pathSeparator)) {
            Cluster.launcher(jar, "com.velocitypowered.proxy.Velocity", velocity.getValue());
        } else {
            Files.copy(Path.of(velocity.getValue()), jar);
        }
        cluster.addNode("eu-1");
        cluster.addNode("eu-2");
        for (var node : List.of("eu-1", "eu-2")) {
            var plugins = Files.createDirectories(cluster.nodeDirectory(node).resolve("templates/permissions/plugins"));
            Files.copy(Path.of(System.getProperty("aether.permissionsPlugin")), plugins.resolve("permissions.jar"));
        }
        cluster.core.templates().create(Json.read("{\"name\":\"permissions\",\"storage\":\"NODE_LOCAL\"}", TemplateRequest.class));
        cluster.group(InstanceKind.SERVER, """
            {"name":"Lobby","minecraftVersion":"26.3","minServers":2,"maxServers":3,"memory":{"min":128,"max":128},
             "routing":{"initial":true}}""");
        cluster.group(InstanceKind.SERVER, """
            {"name":"Game","minecraftVersion":"1.21.11","minServers":1,"maxServers":2,"memory":{"min":128,"max":128},
             "routing":{"fallbackGroups":["Lobby"]}}""");
        cluster.group(InstanceKind.PROXY, """
            {"name":"Proxy","type":"VELOCITY","minecraftVersion":"%s","minServers":2,"maxServers":2,"memory":{"min":256,"max":256},
             "templates":["permissions"],"properties":{"online-mode":"false","advanced.compression-threshold":"-1","advanced.login-ratelimit":"0"},
             "variables":{"forced-host.game.example.net":"Game"},
             "messages":{"moved":"Welcome to <server> after <from>"},
             "proxy":{"motd":[{"firstLine":"<green>Our network","secondLine":"<online> players","hover":["Ask us anything"]}],
              "tablist":{"intervalSeconds":1,"pages":[{"header":"Hello <player>","footer":"You are on <server> of <group>"}]}}}""".formatted(velocity.getKey()));
        cluster.awaitRunning("Lobby", 2);
        cluster.awaitRunning("Game", 1);
        var proxies = cluster.awaitRunning("Proxy", 2);
        var first = proxies.getFirst();
        cluster.await(() -> List.of("Lobby-1", "Lobby-2", "Game-1").stream().allMatch(s ->
            proxies.stream().allMatch(p -> cluster.log(p).stream().anyMatch(l -> l.contains("Server " + s + " is available")))));

        // Two players at once are spread over the lobbies although no server has reported them yet.
        var alex = new Minecraft.Client("Alex", "play.example.net", first.port());
        onGroup(alex, "Lobby");
        var bea = new Minecraft.Client("Bea", "play.example.net", first.port());
        onGroup(bea, "Lobby");
        assertThat(alex.server()).isNotEqualTo(bea.server());
        tracked("Alex", first.name(), alex);
        tracked("Bea", first.name(), bea);
        // The host name decides where others start.
        var cid = new Minecraft.Client("Cid", "game.example.net", proxies.get(1).port());
        onGroup(cid, "Game");
        cluster.await(() -> {
            try {
                return Minecraft.status(first.port()).contains("\"online\":3");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });

        assertThat(Minecraft.status(first.port())).contains("Our network", "3 players", "Ask us anything");
        cluster.await(() -> alex.tablist().contains("Hello Alex") && alex.tablist().toLowerCase(java.util.Locale.ROOT).contains("you are on " + alex.server() + " of lobby"));

        // A server sends a player to a group, the player returns with a command, the controller moves the player.
        cluster.core.instances().command(named(alex.server()), "move Alex GROUP Game").join();
        onGroup(alex, "Game");
        alex.command("hub");
        onGroup(alex, "Lobby");
        tracked("Alex", first.name(), alex);
        cluster.core.players().send(cluster.core.players().require("Alex"), "Game-1").join();
        onGroup(alex, "Game");

        // The same to a group, whose server the proxy chooses, and a message.
        cluster.core.players().sendToGroup(cluster.core.players().require("Alex"), "Lobby").join();
        onGroup(alex, "Lobby");
        tracked("Alex", first.name(), alex);
        cluster.core.players().sendToGroup(cluster.core.players().require("Alex"), "Game").join();
        onGroup(alex, "Game");
        assertThat(cluster.core.players().show(cluster.core.players().online(), new PlayerMessage("<green>News for <b>all", "Above the hotbar",
            new PlayerMessage.Title("Title", null, null, null, null))).join()).isEqualTo(3);
        for (var client : List.of(alex, bea, cid)) {
            cluster.await(() -> client.chat().stream().anyMatch(m -> m.contains("News for") && !m.contains("<green>")));
        }

        // Its server stops: the player is brought back to a lobby.
        cluster.core.instances().stop(named("Game-1"), false);
        onGroup(alex, "Lobby");
        onGroup(cid, "Lobby");
        cluster.await(() -> alex.chat().stream().anyMatch(m -> m.contains("Welcome to Lobby-") && m.contains(" after Game-1")));
        // Bea has the permission to know about it, and Alex does not. The group needs a server, so another one starts.
        cluster.await(() -> bea.chat().stream().anyMatch(m -> m.contains("Server Game-1 stopped")));
        cluster.await(() -> bea.chat().stream().anyMatch(m -> m.matches("(?s).*Server Game-\\d+ started.*")));
        assertThat(alex.chat()).noneMatch(m -> m.contains("Server Game-"));
        assertThat(bea.chat()).as("what was running before is no news").noneMatch(m -> m.contains("Server Lobby-"));

        // A crash moves the player to the other lobby.
        var crashed = alex.server();
        cluster.core.instances().command(named(crashed), "crash").join();
        cluster.await(() -> alex.server() != null && alex.server().startsWith("lobby") && !alex.server().equals(crashed));
        cluster.awaitRunning("Lobby", 2);

        // Maintenance of a server group.
        cluster.await(() -> running("Game").size() == 1);
        var game = running("Game").getFirst();
        cluster.core.instances().update(game, new UpdateInstanceRequest(null, null, null, true));
        cluster.await(() -> cluster.core.view().view(named(game.id())).maintenance());
        Thread.sleep(1500);
        cluster.core.instances().command(named(alex.server()), "move Alex SERVER " + game.name()).join();
        cluster.await(() -> alex.chat().stream().anyMatch(m -> m.contains(game.name() + " is in maintenance")));
        assertThat(alex.server()).startsWith("lobby");

        // Maintenance of the whole group sends its players away, with the text of the group. A running proxy uses new settings at once.
        cluster.core.instances().update(named(game.id()), new UpdateInstanceRequest(null, null, null, false));
        cluster.await(() -> !cluster.core.view().view(named(game.id())).maintenance());
        cluster.await(() -> {
            // The proxies hear of it a moment later.
            cluster.core.players().send(cluster.core.players().require("Cid"), game.name()).exceptionally(e -> null).join();
            return cid.server() != null && cid.server().startsWith("game");
        });
        var changed = (ObjectNode) Json.tree(cluster.core.groups().get(InstanceKind.SERVER, "Game"));
        changed.putObject("messages").put("maintenance", "We are building on <server>");
        cluster.core.groups().update(InstanceKind.SERVER, "Game", Json.mapper().treeToValue(changed, GroupSpec.class));
        cluster.core.groups().setMaintenance(InstanceKind.SERVER, "Game", true);
        onGroup(cid, "Lobby");
        cluster.await(() -> cid.chat().stream().anyMatch(m -> m.contains("We are building on " + game.name())));

        // A kick on a lobby removes the player from the network, with the reason.
        cluster.core.instances().command(named(alex.server()), "remove Alex").join();
        assertThat(alex.reason()).contains("You broke a rule");
        cluster.await(() -> cluster.core.players().online().stream().noneMatch(p -> p.name().equals("Alex")));

        // The proxy stops: its player continues on the other one without noticing much.
        cluster.core.instances().stop(named(first.id()), false);
        cluster.await(() -> bea.port() == proxies.get(1).port());
        onGroup(bea, "Lobby");
        tracked("Bea", proxies.get(1).name(), bea);

        cluster.core.players().kick(cluster.core.players().require("Cid"), "Good night").join();
        assertThat(cid.reason()).contains("Good night");

        // Maintenance of the proxies: those who are there have to leave, others cannot join.
        cluster.core.groups().setMaintenance(InstanceKind.PROXY, "Proxy", true);
        cluster.await(() -> {
            try {
                return Minecraft.status(proxies.get(1).port()).contains("maintenance");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        assertThat(new Minecraft.Client("Dan", "play.example.net", proxies.get(1).port()).reason()).contains("in maintenance");
        assertThat(bea.reason()).contains("in maintenance");
        assertThat(named(proxies.get(1).id()).state()).isEqualTo(InstanceState.RUNNING);
    }
}
