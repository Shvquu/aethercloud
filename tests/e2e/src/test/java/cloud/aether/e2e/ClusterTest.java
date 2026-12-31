package cloud.aether.e2e;

import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.Instance;
import cloud.aether.node.process.ConsoleScreens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Controller, node agents and server processes working together over the real protocols. */
@Timeout(180)
class ClusterTest {
    private static final String SMALL = "\"memory\":{\"min\":128,\"max\":128},\"stopTimeoutSeconds\":10,\"startupTimeoutSeconds\":40";

    @TempDir(cleanup = CleanupMode.NEVER)
    Path directory;
    private Cluster cluster;

    @BeforeEach
    void start() throws Exception {
        cluster = new Cluster(directory);
    }

    @AfterEach
    void stop() throws Exception {
        cluster.close();
    }

    private void lobby(int servers) {
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Lobby\",\"minecraftVersion\":\"26.3\",\"minServers\":" + servers + ",\"maxServers\":6," + SMALL + "}");
    }

    @Test
    void runsServersAndProxiesOnThreeRoots() throws Exception {
        for (var name : List.of("eu", "us", "asia")) {
            cluster.addNode(name);
        }
        lobby(3);
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Old\",\"minecraftVersion\":\"1.21.11\",\"minServers\":1," + SMALL + "}");
        cluster.group(InstanceKind.PROXY, "{\"name\":\"Proxy\",\"type\":\"VELOCITY\",\"minServers\":2,\"maxServers\":2," + SMALL + "}");
        var lobbies = cluster.awaitRunning("Lobby", 3);
        cluster.awaitRunning("Old", 1);
        var proxies = cluster.awaitRunning("Proxy", 2);
        assertThat(lobbies.stream().map(Instance::rootId).distinct()).hasSize(3);
        assertThat(proxies.stream().map(Instance::rootId).distinct()).hasSize(2);
        // Every proxy knows all four servers, whatever root they are on.
        for (var proxy : proxies) {
            cluster.await(() -> {
                cluster.core.instances().command(proxy, "backends").join();
                var log = cluster.log(proxy);
                return cluster.core.instanceRepository().findAll().stream().filter(i -> i.kind() == InstanceKind.SERVER)
                    .allMatch(i -> log.contains("backend " + i.name() + " 127.0.0.1:" + i.port()));
            });
        }
        cluster.core.instances().command(proxies.getFirst(), "join Alex Lobby-1").join();
        cluster.await(() -> cluster.core.players().count() == 1);
        assertThat(cluster.core.players().require("Alex").serverName()).isEqualTo("Lobby-1");
        cluster.core.players().send(cluster.core.players().require("Alex"), "Lobby-2").join();
        cluster.await(() -> cluster.log(proxies.getFirst()).contains("send Alex to Lobby-2"));
        cluster.core.instances().command(lobbies.getFirst(), "publish chat Lobby hello").join();
        cluster.await(() -> cluster.log(lobbies.get(1)).contains("message chat \"hello\"") && cluster.log(lobbies.get(2)).contains("message chat \"hello\""));
        assertThat(cluster.log(lobbies.getFirst())).doesNotContain("message chat \"hello\"");
        cluster.await(() -> cluster.core.state().stats(lobbies.getFirst().id()).filter(s -> s.tps() != null && s.memoryMb() > 0).isPresent());
    }

    @Test
    void pluginsUseTheApisWithThePermissionsOfTheirGroup() throws Exception {
        cluster.addNode("eu");
        cluster.addNode("us");
        lobby(1);
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Admin\",\"minecraftVersion\":\"26.3\",\"minServers\":1,\"pluginPermissions\":[\"groups.*\",\"players.*\"]," + SMALL + "}");
        cluster.group(InstanceKind.PROXY, "{\"name\":\"Proxy\",\"type\":\"VELOCITY\",\"minServers\":1," + SMALL + "}");
        var lobby = cluster.awaitRunning("Lobby", 1).getFirst();
        var admin = cluster.awaitRunning("Admin", 1).getFirst();
        var proxy = cluster.awaitRunning("Proxy", 1).getFirst();
        cluster.core.instances().command(proxy, "join Alex Lobby-1").join();
        cluster.await(() -> cluster.core.players().count() == 1);

        console(lobby, "groups", "answer Plugins on servers of group 'Lobby' need the permission 'groups.read'");
        console(admin, "groups", "answer [");
        console(admin, "tell welcome", "answer 1");
        cluster.await(() -> cluster.log(proxy).contains("show Alex welcome"));
        console(admin, "transfer Alex Lobby", "answer transferred");
        assertThat(cluster.log(proxy)).contains("send Alex to group Lobby such as Lobby-1");
        console(admin, "minimum Lobby 2", "answer Lobby 2");
        cluster.awaitRunning("Lobby", 2);
        console(admin, "minimum Nothing 2", "answer Group 'Nothing' does not exist");
    }

    /** Runs a line and waits until the console shows a line with this beginning. */
    private void console(Instance instance, String line, String answer) throws InterruptedException {
        cluster.core.instances().command(instance, line).join();
        cluster.await(() -> cluster.log(instance).stream().anyMatch(l -> l.startsWith(answer)));
    }

    @Test
    void recoversFromCrashesAndStopsCleanly() throws Exception {
        cluster.addNode("eu");
        lobby(1);
        var lobby = cluster.awaitRunning("Lobby", 1).getFirst();
        var seen = new CopyOnWriteArrayList<String>();
        try (var watch = cluster.core.consoles().watch(lobby, seen::addAll)) {
            watch.started().join();
            cluster.core.instances().command(lobby, "hello").join();
            cluster.await(() -> seen.contains("unknown command hello"));
        }
        // Output is complete from the first moment, also for whoever closes a console and opens it again at once.
        for (int i = 0; i < 12; i++) {
            var answer = "unknown command again-" + i;
            try (var watch = cluster.core.consoles().watch(lobby, seen::addAll)) {
                watch.started().join();
                cluster.core.instances().command(lobby, "again-" + i).join();
                cluster.await(() -> seen.contains(answer));
            }
            Thread.sleep(i * 25);
        }
        cluster.core.instances().command(lobby, "crash");
        cluster.await(() -> cluster.members("Lobby").getFirst().crashes() == 1);
        var crash = cluster.core.instanceRepository().findCrashes(lobby.id(), 1).getFirst();
        assertThat(crash.exitCode()).isEqualTo(7);
        assertThat(crash.logTail()).contains("unknown command hello");
        cluster.awaitRunning("Lobby", 1);
        cluster.core.groups().delete(InstanceKind.SERVER, "Lobby", true);
        assertThat(cluster.core.instanceRepository().findAll()).isEmpty();
        assertThat(cluster.nodeDirectory("eu").resolve("instances/" + lobby.id())).doesNotExist();
    }

    @Test
    void serversSurviveRestartsOfAgentAndController() throws Exception {
        cluster.addNode("eu");
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Survival\",\"minecraftVersion\":\"26.3\",\"persistent\":true,\"minServers\":1," + SMALL + "}");
        var before = cluster.awaitRunning("Survival", 1).getFirst();
        long pid = pid(before);
        cluster.stopNode("eu");
        assertThat(ProcessHandle.of(pid)).isPresent();
        cluster.await(() -> cluster.core.state().status(cluster.core.view().requireRoot("eu")) != NodeStatus.ONLINE);
        cluster.startNode("eu");
        assertThat(pid(before)).isEqualTo(pid);
        cluster.stopController();
        Thread.sleep(500);
        cluster.startController();
        cluster.await(() -> cluster.core.state().status(cluster.core.view().requireRoot("eu")) == NodeStatus.ONLINE);
        var after = cluster.awaitRunning("Survival", 1).getFirst();
        assertThat(after.id()).isEqualTo(before.id());
        assertThat(after.crashes()).isZero();
        assertThat(pid(after)).isEqualTo(pid);
        // The input of the console outlives the agent that opened it.
        cluster.await(() -> cluster.core.state().stats(after.id()).filter(s -> s.heapMaxMb() > 0).isPresent());
        cluster.core.instances().command(after, "hello again").join();
        cluster.await(() -> cluster.log(after).contains("unknown command hello again"));
        if (ConsoleScreens.isInstalled()) {
            assertThat(new ConsoleScreens(cluster.nodeDirectory("eu").resolve("screens")).sessions()).extracting(ConsoleScreens.Session::name).containsExactly("Survival-1");
        }
        cluster.core.instances().stop(after, false);
        cluster.await(() -> cluster.members("Survival").getFirst().state() == InstanceState.STOPPED);
        assertThat(ProcessHandle.of(pid).filter(ProcessHandle::isAlive)).isEmpty();
        assertThat(cluster.nodeDirectory("eu").resolve("instances/" + after.id() + "/server.properties")).as("persistent data stays").exists();
        cluster.core.instances().start(after);
        cluster.awaitRunning("Survival", 1);
    }

    private long pid(Instance instance) {
        return cluster.core.instances().send(instance, new cloud.aether.protocol.message.NodeMessages.ListProcesses(),
            cloud.aether.protocol.message.NodeMessages.ProcessList.class).join().processes().stream().filter(p -> p.instanceId().equals(instance.id()))
            .findFirst().orElseThrow().pid();
    }

    @Test
    void nodesInContainersTakeTheirServersDown() throws Exception {
        cluster.addNode("eu");
        cluster.stopNode("eu");
        cluster.startNode("eu", true);
        lobby(2);
        var pids = cluster.awaitRunning("Lobby", 2).stream().map(this::pid).toList();
        var started = System.nanoTime();
        cluster.stopNode("eu");
        // The controller replaces stopped servers, and must not do that on a node that is about to end.
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(20));
        assertThat(pids).allMatch(pid -> ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isEmpty());
        cluster.startNode("eu", true);
        cluster.awaitRunning("Lobby", 2);
    }

    @Test
    void movesServersAwayFromALostRoot() throws Exception {
        cluster.addNode("eu");
        cluster.addNode("us");
        lobby(2);
        cluster.awaitRunning("Lobby", 2);
        var us = cluster.core.view().requireRoot("us");
        cluster.stopNode("eu");
        cluster.await(() -> cluster.members("Lobby").stream().filter(i -> us.id().equals(i.rootId()) && i.state() == InstanceState.RUNNING).count() == 2);
        cluster.startNode("eu");
        cluster.awaitRunning("Lobby", 2);
        try (var left = Files.list(cluster.nodeDirectory("eu").resolve("instances"))) {
            assertThat(left).as("the replaced instance was discarded").isEmpty();
        }
    }

    @Test
    void explainsFailedStarts() throws Exception {
        cluster.addNode("eu");
        Files.createDirectories(cluster.nodeDirectory("eu").resolve("templates/slow"));
        Files.writeString(cluster.nodeDirectory("eu").resolve("templates/slow/never-ready"), "");
        cluster.core.templates().create(cloud.aether.common.util.Json.read("{\"name\":\"slow\",\"storage\":\"NODE_LOCAL\"}", cloud.aether.api.model.TemplateRequest.class));
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Slow\",\"minecraftVersion\":\"26.3\",\"templates\":[\"slow\"],\"memory\":{\"min\":128,\"max\":128},"
            + "\"startupTimeoutSeconds\":5,\"recovery\":{\"restartOnCrash\":false}}");
        cluster.core.instances().create(InstanceKind.SERVER, new CreateInstanceRequest("Slow", null, 1, true));
        cluster.await(() -> cluster.members("Slow").getFirst().state() == InstanceState.CRASHED);
        assertThat(cluster.members("Slow").getFirst().lastError()).contains("not ready within 5 seconds");
        assertThatThrownBy(() -> cluster.core.instances().command(cluster.members("Slow").getFirst(), "x")).hasMessageContaining("not running");
    }

    @Test
    void runsServerJarsFromTemplates() throws Exception {
        cluster.addNode("eu");
        var template = cluster.nodeDirectory("eu").resolve("templates/own");
        Files.createDirectories(template.resolve("config"));
        Cluster.launcher(template.resolve("server.jar"), FakeServer.class.getName(), System.getProperty("java.class.path"));
        Files.writeString(template.resolve("server.properties"), "server-port=${aether.port}\nmotd=${greeting} ${unknown}\n");
        Files.writeString(template.resolve("config/paper-global.yml"), "secret: \"${aether.forwarding-secret}\"\n");
        cluster.core.templates().create(cloud.aether.common.util.Json.read("{\"name\":\"own\",\"storage\":\"NODE_LOCAL\"}", cloud.aether.api.model.TemplateRequest.class));
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Own\",\"type\":\"CUSTOM\",\"minecraftVersion\":\"1.21.11\",\"templates\":[\"own\"],\"minServers\":1,"
            + "\"variables\":{\"greeting\":\"Hi\"}," + SMALL + "}");
        cluster.await(() -> cluster.members("Own").size() == 1 && cluster.members("Own").getFirst().state() == InstanceState.RUNNING);
        var server = cluster.members("Own").getFirst();
        var files = cluster.nodeDirectory("eu").resolve("instances").resolve(server.id());
        assertThat(files.resolve("server.properties")).hasContent("server-port=" + server.port() + "\nmotd=Hi ${unknown}\n");
        assertThat(files.resolve("config/paper-global.yml")).content().contains(cluster.core.settings().forwardingSecret());
    }

    private void setPersistent(boolean persistent) {
        var tree = (tools.jackson.databind.node.ObjectNode) Json.tree(cluster.core.groups().get(InstanceKind.SERVER, "Survival"));
        cluster.core.groups().update(InstanceKind.SERVER, "Survival", Json.read(tree.put("persistent", persistent).toString(), GroupSpec.class), true);
    }

    private void restart(Instance server) throws InterruptedException {
        var before = cluster.members("Survival").getFirst().startedAt();
        cluster.core.instances().restart(server);
        cluster.await(() -> !before.equals(cluster.members("Survival").getFirst().startedAt()));
        cluster.awaitRunning("Survival", 1);
    }

    @Test
    void switchesPersistenceWhileServersRun() throws Exception {
        cluster.addNode("eu");
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Survival\",\"minecraftVersion\":\"26.3\",\"minServers\":1," + SMALL + "}");
        var server = cluster.awaitRunning("Survival", 1).getFirst();
        var world = cluster.nodeDirectory("eu").resolve("instances/" + server.id() + "/world.dat");
        var discarded = cluster.nodeDirectory("eu").resolve("discarded");
        Files.writeString(world, "temporary");
        restart(server);
        assertThat(world).as("not persistent yet").doesNotExist();

        Files.writeString(world, "first");
        setPersistent(true);
        // The agent remembers it, also when it was restarted in between.
        cluster.stopNode("eu");
        cluster.startNode("eu");
        restart(server);
        assertThat(world).hasContent("first");
        restart(server);
        assertThat(world).hasContent("first");

        setPersistent(false);
        assertThat(world).as("files stay until the next start").hasContent("first");
        restart(server);
        assertThat(world).doesNotExist();
        var kept = discarded.resolve("Survival-1-" + server.id());
        assertThat(kept.resolve("world.dat")).hasContent("first");

        // A second time, the first copy is still there.
        Files.writeString(world, "second");
        setPersistent(true);
        restart(server);
        setPersistent(false);
        restart(server);
        assertThat(kept.resolve("world.dat")).hasContent("first");
        try (var copies = Files.list(discarded)) {
            assertThat(copies.filter(c -> !c.equals(kept))).singleElement().satisfies(c -> assertThat(c.resolve("world.dat")).hasContent("second"));
        }
        restart(server);
        try (var copies = Files.list(discarded)) {
            assertThat(copies).as("servers that are not persistent leave nothing behind").hasSize(2);
        }
    }

    @Test
    void keepsWorldsThatTheControllerDoesNotKnow() throws Exception {
        cluster.addNode("eu");
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Survival\",\"minecraftVersion\":\"26.3\",\"persistent\":true,\"maxServers\":2," + SMALL + "}");
        cluster.core.instances().create(InstanceKind.SERVER, new CreateInstanceRequest("Survival", null, 2, true));
        var servers = cluster.awaitRunning("Survival", 2);
        var forgotten = servers.getFirst();
        var deleted = servers.getLast();
        for (var server : servers) {
            Files.writeString(cluster.nodeDirectory("eu").resolve("instances/" + server.id() + "/world.dat"), server.name());
        }
        cluster.stopNode("eu");
        cluster.await(() -> cluster.core.state().status(cluster.core.view().requireRoot("eu")) != NodeStatus.ONLINE);
        // What a controller looks like that was restored from an older backup.
        cluster.db.database().jdbc().sql("DELETE FROM instances WHERE id = :id").param("id", forgotten.id()).update();
        cluster.core.instances().delete(deleted);
        cluster.startNode("eu");
        var kept = cluster.nodeDirectory("eu").resolve("discarded/" + forgotten.name() + "-" + forgotten.id() + "/world.dat");
        cluster.await(() -> Files.exists(kept) && cluster.members("Survival").isEmpty());
        assertThat(kept).hasContent(forgotten.name());
        assertThat(cluster.nodeDirectory("eu").resolve("instances/" + deleted.id())).doesNotExist();
        assertThat(cluster.nodeDirectory("eu").resolve("instances/" + forgotten.id())).doesNotExist();
    }
}
