package cloud.aether.controller.core;

import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceStats;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.ResourceUsage;
import cloud.aether.api.model.Rollout;
import cloud.aether.api.model.RootRequest;
import cloud.aether.api.model.RootState;
import cloud.aether.api.model.TemplateRequest;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.Handshake;
import cloud.aether.protocol.message.NodeMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Runs the whole control plane against simulated nodes, with a clock the test moves. */
class LifecycleTest {
    static final class ManualClock extends Clock {
        volatile Instant now = Instant.parse("2027-01-01T00:00:00Z");

        void advance(int seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Behaves like node agents whose processes start instantly. */
    final class FakeNodes implements NodeGateway {
        final Map<String, Root> connected = new ConcurrentHashMap<>();
        final Map<String, Map<String, NodeMessages.StartInstance>> running = new ConcurrentHashMap<>();
        final Map<String, Backends.View> backends = new ConcurrentHashMap<>();
        final List<Object> received = java.util.Collections.synchronizedList(new ArrayList<>());
        volatile boolean refuse;
        volatile boolean shuttingDown;

        @Override
        public boolean isConnected(String nodeId) {
            return connected.containsKey(nodeId);
        }

        @Override
        public <T> CompletableFuture<T> request(String nodeId, Object message, Class<T> type, Duration timeout) {
            var root = connected.get(nodeId);
            if (root == null) {
                return CompletableFuture.failedFuture(new AetherException(ErrorCode.NODE_UNAVAILABLE, "not connected"));
            }
            received.add(message);
            var mine = running.computeIfAbsent(nodeId, id -> new ConcurrentHashMap<>());
            switch (message) {
                case NodeMessages.StartInstance start -> {
                    if (shuttingDown) {
                        return CompletableFuture.failedFuture(new AetherException(ErrorCode.NODE_UNAVAILABLE, "The node is shutting down"));
                    }
                    if (refuse) {
                        return CompletableFuture.failedFuture(new AetherException(ErrorCode.INTERNAL, "no Java runtime"));
                    }
                    mine.put(start.instanceId(), start);
                    report(root, start.instanceId(), InstanceState.STARTING);
                    report(root, start.instanceId(), InstanceState.RUNNING);
                }
                case NodeMessages.StopInstance stop -> {
                    mine.remove(stop.instanceId());
                    report(root, stop.instanceId(), InstanceState.STOPPING);
                    report(root, stop.instanceId(), InstanceState.STOPPED);
                }
                case NodeMessages.DeleteInstance delete -> mine.remove(delete.instanceId());
                default -> { }
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean send(String nodeId, Object message) {
            received.add(message);
            var view = backends.computeIfAbsent(nodeId, id -> new Backends.View());
            if (message instanceof Backends.Snapshot snapshot) {
                view.apply(snapshot);
            } else if (message instanceof Backends.Delta delta) {
                view.apply(delta);
            }
            return connected.containsKey(nodeId);
        }

        @Override
        public void disconnect(String nodeId, String reason) {
            connected.remove(nodeId);
        }

        void report(Root root, String instance, InstanceState state) {
            core.nodeEvents().onInstanceState(root, new NodeMessages.InstanceStateChanged(instance, state, null,
                state == InstanceState.CRASHED ? "exit code 1" : null, List.of("last line"), clock.now));
        }

        void crash(Instance instance) {
            var root = core.rootRepository().find(instance.rootId()).orElseThrow();
            running.get(root.node().id()).remove(instance.id());
            report(root, instance.id(), InstanceState.CRASHED);
        }

        List<String> connect(Root root) {
            connected.put(root.node().id(), root);
            var reports = running.computeIfAbsent(root.node().id(), id -> new ConcurrentHashMap<>()).values().stream()
                .map(s -> new NodeMessages.InstanceReport(s.instanceId(), InstanceState.RUNNING, s.port(), clock.now)).toList();
            var discard = core.nodeEvents().onSnapshot(root, new Handshake.NodeSnapshot(root.name(),
                new HardwareInfo("Linux", "amd64", "cpu", 16, 64_000, 500_000, "25"), reports), "10.0.0.1").discard();
            discard.forEach(running.get(root.node().id())::remove);
            return discard;
        }

        void lose(Root root) {
            connected.remove(root.node().id());
            core.nodeEvents().onDisconnect(root, "network failure");
        }
    }

    @TempDir
    Path directory;
    private final ManualClock clock = new ManualClock();
    private final FakeNodes nodes = new FakeNodes();
    private final Map<String, Integer> players = new ConcurrentHashMap<>();
    private TestDatabase db;
    private ControllerCore core;

    @BeforeEach
    void start() {
        db = new TestDatabase();
        core = open();
        core.settings().updateNetwork(new NetworkSettings("Test", true, 5));
    }

    private ControllerCore open() {
        return new ControllerCore(db.database(), nodes, new ControllerCore.Options(CoreConfig.defaults(), SecurityConfig.defaults(),
            new SecretBox(new byte[32]), "fingerprint", "controller:7420", directory), clock);
    }

    @AfterEach
    void stop() {
        core.close();
        db.close();
    }

    private Root addRoot(String name) {
        core.roots().register(new RootRequest(name, null, name + ".example.net", null, null, "eu", null, null, null, null, null, null, null));
        var root = core.view().requireRoot(name);
        db.database().jdbc().sql("UPDATE nodes SET public_key = 'key' WHERE id = :id").param("id", root.node().id()).update();
        root = core.view().requireRoot(name);
        nodes.connect(root);
        return root;
    }

    private static GroupSpec group(String name, String extra) {
        return Json.read("{\"name\":\"" + name + "\",\"minecraftVersion\":\"26.3\"" + (extra.isEmpty() ? "" : "," + extra) + "}", GroupSpec.class);
    }

    private GroupSpec addGroup(String name, String extra) {
        return core.groups().create(InstanceKind.SERVER, group(name, extra));
    }

    private List<Instance> members(String group) {
        return core.instanceRepository().findByGroup(group);
    }

    private Instance only(String group) {
        assertThat(members(group)).hasSize(1);
        return members(group).getFirst();
    }

    /** One second of the running system: heartbeats, connectivity check, reconciliation. */
    private void tick() {
        clock.advance(1);
        for (var root : nodes.connected.values()) {
            var stats = nodes.running.getOrDefault(root.node().id(), Map.of()).keySet().stream()
                .map(id -> new InstanceStats(id, 10, 500, 200, 2048, players.getOrDefault(id, 0), 100, 20.0, 5.0, 60)).toList();
            core.nodeEvents().onHeartbeat(root, new NodeMessages.Heartbeat(new ResourceUsage(10, 1, 4000, 64_000, 1000, 500_000, 0, 0, 60), stats));
        }
        for (var root : core.rootRepository().findAll()) {
            if (core.state().status(root) == NodeStatus.UNREACHABLE) {
                core.instances().onRootLost(root);
            }
        }
        core.reconciler().run();
    }

    private void eventually(BooleanSupplier condition) {
        for (int i = 0; i < 400; i++) {
            tick();
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Condition not reached; instances: " + core.instanceRepository().findAll());
    }

    private void eventuallyRunning(String group, int count) {
        eventually(() -> members(group).size() == count && members(group).stream().allMatch(i -> i.state() == InstanceState.RUNNING));
    }

    @Test
    void keepsTheMinimumRunningAndSpreadsOverRoots() {
        addRoot("a");
        addRoot("b");
        addRoot("c");
        addGroup("Lobby", "\"minServers\":3,\"maxServers\":5");
        eventuallyRunning("Lobby", 3);
        assertThat(members("Lobby").stream().map(Instance::rootId).distinct()).hasSize(3);
        assertThat(members("Lobby").stream().map(Instance::name)).containsExactlyInAnyOrder("Lobby-1", "Lobby-2", "Lobby-3");
    }

    @Test
    void refusesToStartWithoutTheEula() {
        core.settings().updateNetwork(new NetworkSettings("Test", false, 5));
        addRoot("a");
        addGroup("Lobby", "\"minServers\":1");
        tick();
        tick();
        assertThat(only("Lobby").state()).isEqualTo(InstanceState.PENDING);
        assertThat(only("Lobby").lastError()).contains("EULA");
        assertThat(core.diagnostics().run()).anyMatch(f -> f.message().contains("EULA"));
    }

    @Test
    void restartsCrashedInstancesAndGivesUpEventually() {
        addRoot("a");
        addGroup("Lobby", "\"minServers\":1");
        eventuallyRunning("Lobby", 1);
        var id = only("Lobby").id();
        nodes.crash(only("Lobby"));
        assertThat(only("Lobby").state()).isEqualTo(InstanceState.CRASHED);
        assertThat(core.instanceRepository().findCrashes(id, 10)).singleElement().satisfies(c -> assertThat(c.logTail()).containsExactly("last line"));
        eventuallyRunning("Lobby", 1);
        assertThat(only("Lobby").id()).isEqualTo(id);
        nodes.crash(only("Lobby"));
        eventuallyRunning("Lobby", 1);
        nodes.crash(only("Lobby"));
        for (int i = 0; i < 200; i++) {
            tick();
        }
        assertThat(only("Lobby").state()).isEqualTo(InstanceState.CRASHED);
        assertThat(only("Lobby").lastError()).contains("gave up after 3 crashes");
        core.monitoring().evaluate();
        assertThat(core.monitoring().openAlerts()).anyMatch(a -> a.rule().equals("instance-failed"));
        core.instances().start(only("Lobby"));
        eventuallyRunning("Lobby", 1);
        core.monitoring().evaluate();
        assertThat(core.monitoring().openAlerts()).isEmpty();
    }

    @Test
    void replacesDynamicInstancesOfAFailedRootAndDiscardsTheOldOnes() {
        var a = addRoot("a");
        var b = addRoot("b");
        addGroup("Lobby", "\"minServers\":2,\"maxServers\":4");
        addGroup("Survival", "\"minServers\":1,\"persistent\":true,\"placement\":{\"roots\":[\"a\"]}");
        eventuallyRunning("Lobby", 2);
        eventuallyRunning("Survival", 1);
        var lost = members("Lobby").stream().filter(i -> a.id().equals(i.rootId())).findFirst().orElseThrow();
        nodes.lose(a);
        assertThat(core.state().status(a)).isEqualTo(NodeStatus.DEGRADED);
        eventually(() -> only("Survival").state() == InstanceState.LOST);
        eventually(() -> members("Lobby").stream().filter(i -> i.state() == InstanceState.RUNNING && b.id().equals(i.rootId())).count() == 2);
        core.monitoring().evaluate();
        assertThat(core.monitoring().openAlerts()).anyMatch(x -> x.rule().equals("root-unreachable"));
        assertThat(only("Survival").state()).isEqualTo(InstanceState.LOST);
        assertThat(nodes.connect(a)).isEmpty();
        eventually(() -> nodes.received.contains(new NodeMessages.DeleteInstance(lost.id())));
        eventuallyRunning("Lobby", 2);
        assertThat(only("Survival").state()).isEqualTo(InstanceState.RUNNING);
    }

    @Test
    void aShortDisconnectChangesNothing() {
        var a = addRoot("a");
        addGroup("Lobby", "\"minServers\":1");
        eventuallyRunning("Lobby", 1);
        var before = only("Lobby");
        nodes.lose(a);
        for (int i = 0; i < 20; i++) {
            tick();
        }
        assertThat(only("Lobby")).isEqualTo(before);
        assertThat(nodes.connect(a)).isEmpty();
        tick();
        assertThat(only("Lobby").state()).isEqualTo(InstanceState.RUNNING);
        assertThat(only("Lobby").id()).isEqualTo(before.id());
    }

    @Test
    void survivesAControllerRestart() {
        var a = addRoot("a");
        addGroup("Lobby", "\"minServers\":1");
        eventuallyRunning("Lobby", 1);
        var before = only("Lobby");
        core.close();
        nodes.connected.clear();
        core = open();
        tick();
        assertThat(only("Lobby").state()).isEqualTo(InstanceState.RUNNING);
        nodes.connect(a);
        tick();
        assertThat(only("Lobby").id()).isEqualTo(before.id());
        assertThat(only("Lobby").state()).isEqualTo(InstanceState.RUNNING);
    }

    @Test
    void drainsARootWithoutTouchingPersistentInstances() {
        var a = addRoot("a");
        var b = addRoot("b");
        addGroup("Lobby", "\"minServers\":2,\"maxServers\":4");
        addGroup("Survival", "\"minServers\":1,\"persistent\":true,\"placement\":{\"roots\":[\"a\"]}");
        eventuallyRunning("Lobby", 2);
        eventuallyRunning("Survival", 1);
        var busy = members("Lobby").stream().filter(i -> a.id().equals(i.rootId())).findFirst().orElseThrow();
        players.put(busy.id(), 5);
        core.roots().setState("a", RootState.DRAINING);
        eventually(() -> members("Lobby").stream().filter(i -> b.id().equals(i.rootId()) && i.state() == InstanceState.RUNNING).count() == 2);
        assertThat(core.instanceRepository().find(busy.id())).as("still has players").isPresent();
        players.put(busy.id(), 0);
        eventuallyRunning("Lobby", 2);
        assertThat(members("Lobby")).allMatch(i -> b.id().equals(i.rootId()));
        assertThat(only("Survival").rootId()).isEqualTo(a.id());
        assertThatThrownBy(() -> core.roots().delete("a", false)).hasMessageContaining("still hosts");
    }

    @Test
    void stopStartRestartAndDelete() {
        addRoot("a");
        addGroup("Survival", "\"persistent\":true,\"maxServers\":2");
        var created = core.instances().create(InstanceKind.SERVER, new CreateInstanceRequest("Survival", null, 1, true)).getFirst();
        eventuallyRunning("Survival", 1);
        int port = only("Survival").port();
        core.instances().stop(created, false);
        eventually(() -> only("Survival").state() == InstanceState.STOPPED);
        tick();
        assertThat(only("Survival").state()).isEqualTo(InstanceState.STOPPED);
        core.instances().start(created);
        eventuallyRunning("Survival", 1);
        assertThat(only("Survival").port()).isEqualTo(port);
        core.instances().restart(created);
        eventually(() -> nodes.received.stream().filter(m -> m instanceof NodeMessages.StartInstance).count() == 3);
        eventuallyRunning("Survival", 1);
        core.instances().delete(created);
        eventually(() -> members("Survival").isEmpty());
        assertThat(nodes.received).anyMatch(m -> m instanceof NodeMessages.DeleteInstance);
    }

    @Test
    void reportsWhyNothingFits() {
        addRoot("a");
        addGroup("Huge", "\"minServers\":1,\"memory\":{\"max\":100000}");
        tick();
        tick();
        assertThat(only("Huge").state()).isEqualTo(InstanceState.PENDING);
        assertThat(only("Huge").lastError()).contains("a");
        assertThat(core.diagnostics().run()).anyMatch(f -> f.category().equals("placement"));
    }

    @Test
    void aRefusedStartCountsAsCrash() {
        addRoot("a");
        nodes.refuse = true;
        addGroup("Lobby", "\"minServers\":1");
        eventually(() -> only("Lobby").state() == InstanceState.CRASHED);
        assertThat(only("Lobby").lastError()).contains("no Java runtime");
    }

    @Test
    void scalesWithLoadAndBack() {
        addRoot("a");
        addGroup("Lobby", "\"minServers\":1,\"maxServers\":3,\"scaling\":{\"enabled\":true,\"maxPlayers\":10,\"cooldownSeconds\":5}");
        var scaling = new ScalingEngine(new cloud.aether.controller.database.GroupRepository(db.database()), core.instanceRepository(), core.state(), clock);
        eventuallyRunning("Lobby", 1);
        players.put(only("Lobby").id(), 9);
        eventually(() -> {
            scaling.run();
            return members("Lobby").stream().filter(i -> i.state() == InstanceState.RUNNING).count() == 2;
        });
        players.clear();
        eventually(() -> {
            scaling.run();
            return members("Lobby").size() == 1;
        });
        core.groups().setManualCount(InstanceKind.SERVER, "Lobby", 3);
        eventuallyRunning("Lobby", 3);
        assertThatThrownBy(() -> core.groups().setManualCount(InstanceKind.SERVER, "Lobby", 4)).hasMessageContaining("at most 3");
    }

    @Test
    void tellsEachNodeHowToReachTheBackends() {
        var a = addRoot("a");
        var b = addRoot("b");
        addGroup("Lobby", "\"minServers\":2,\"maxServers\":4");
        eventuallyRunning("Lobby", 2);
        core.backends().run();
        var onA = members("Lobby").stream().filter(i -> a.id().equals(i.rootId())).findFirst().orElseThrow();
        assertThat(nodes.backends.get(a.node().id()).snapshot().backends()).anySatisfy(x -> {
            assertThat(x.instanceId()).isEqualTo(onA.id());
            assertThat(x.host()).isEqualTo("127.0.0.1");
        });
        assertThat(nodes.backends.get(b.node().id()).snapshot().backends()).anySatisfy(x -> {
            assertThat(x.instanceId()).isEqualTo(onA.id());
            assertThat(x.host()).isEqualTo("a.example.net");
        });
        core.roots().update("a", new RootRequest(null, null, null, "10.0.0.1", "dc1", null, null, null, null, null, null, null, null));
        core.backends().run();
        assertThat(nodes.backends.get(b.node().id()).snapshot().backends()).as("no private address without a shared network").anyMatch(x -> x.host().equals("a.example.net"));
        core.roots().update("b", new RootRequest(null, null, null, "10.0.0.2", "dc1", null, null, null, null, null, null, null, null));
        core.backends().run();
        assertThat(nodes.backends.get(b.node().id()).snapshot().backends()).anyMatch(x -> x.host().equals("10.0.0.1"));
        nodes.crash(onA);
        core.backends().run();
        assertThat(nodes.backends.get(b.node().id()).snapshot().backends()).noneMatch(x -> x.instanceId().equals(onA.id()));
    }

    @Test
    void ordersProxiesForExternalLoadBalancers() {
        for (var name : List.of("frankfurt", "new-york", "sydney")) {
            addRoot(name);
        }
        var position = Map.of("frankfurt", new double[] {50.1, 8.7}, "new-york", new double[] {40.7, -74.0}, "sydney", new double[] {-33.9, 151.2});
        position.forEach((name, p) -> core.roots().update(name, Json.read("{\"region\":\"" + name + "\",\"latitude\":" + p[0] + ",\"longitude\":" + p[1]
            + "}", RootRequest.class)));
        var proxy = "\"type\":\"VELOCITY\",";
        core.groups().create(InstanceKind.PROXY, Json.read("{\"name\":\"Backup\"," + proxy + "\"minServers\":1,\"maxServers\":1}", GroupSpec.class));
        core.groups().create(InstanceKind.PROXY, Json.read("{\"name\":\"Proxy\"," + proxy + "\"minServers\":3,\"maxServers\":3,"
            + "\"routing\":{\"strategy\":\"least-connections\",\"fallbackGroups\":[\"Backup\"]}}", GroupSpec.class));
        eventuallyRunning("Proxy", 3);
        eventuallyRunning("Backup", 1);
        core.roots().update("sydney", Json.read("{\"priority\":10}", RootRequest.class));
        Function<String, List<String>> order = strategy -> core.proxies().endpoints("Proxy", strategy, new ClientOrigin("sydney", 48.0, 2.0)).stream()
            .map(e -> e.root()).toList();
        var at = members("Proxy").stream().collect(java.util.stream.Collectors.toMap(i -> core.view().view(i).rootName(), i -> i));
        players.put(at.get("frankfurt").id(), 30);
        players.put(at.get("new-york").id(), 10);
        players.put(at.get("sydney").id(), 20);
        tick();
        assertThat(order.apply(null)).as("the strategy of the group").containsExactly("new-york", "sydney", "frankfurt");
        assertThat(order.apply("geographic")).containsExactly("frankfurt", "new-york", "sydney");
        assertThat(core.proxies().endpoints("Proxy", "geographic", new ClientOrigin("sydney", null, null)).getFirst().root()).isEqualTo("sydney");
        assertThat(order.apply("priority").getFirst()).isEqualTo("sydney");
        assertThat(order.apply("health").getFirst()).isEqualTo("new-york");
        assertThat(java.util.stream.IntStream.range(0, 3).mapToObj(i -> order.apply("round-robin").getFirst()).distinct()).hasSize(3);
        assertThatThrownBy(() -> order.apply("nonsense")).hasMessageContaining("least-connections");
        core.proxies().register("reverse", (usable, origin) -> usable.reversed());
        assertThat(order.apply("reverse")).hasSize(3);
        // A proxy that is lost, drained or full is not offered; without any proxy the fallback group takes over.
        nodes.lose(core.view().requireRoot("new-york"));
        clock.advance(60);
        assertThat(order.apply(null)).doesNotContain("new-york");
        core.groups().setMaintenance(InstanceKind.PROXY, "Proxy", true);
        assertThat(core.proxies().endpoints("Proxy", null, null)).allMatch(e -> e.group().equals("Backup"));
    }

    @Test
    void tracksPlayersAcrossProxiesAndServers() {
        var a = addRoot("a");
        addGroup("Lobby", "\"minServers\":2,\"maxServers\":4");
        core.groups().create(InstanceKind.PROXY, Json.read("{\"name\":\"Proxy\",\"type\":\"VELOCITY\",\"minServers\":2,\"maxServers\":2}", GroupSpec.class));
        eventuallyRunning("Lobby", 2);
        eventuallyRunning("Proxy", 2);
        var proxies = members("Proxy");
        var uuid = UUID.randomUUID();
        var action = NodeMessages.PlayerEvent.Action.JOIN;
        core.nodeEvents().onPlayer(a, new NodeMessages.PlayerEvent(proxies.get(0).id(), action, uuid, "Alex", null, clock.now));
        var lobby = members("Lobby").getFirst();
        core.nodeEvents().onPlayer(a, new NodeMessages.PlayerEvent(lobby.id(), action, uuid, "Alex", null, clock.now));
        assertThat(core.players().require("alex").serverName()).isEqualTo(lobby.name());
        assertThat(core.players().count()).isEqualTo(1);
        core.players().send(core.players().require("Alex"), members("Lobby").get(1).name()).join();
        assertThat(nodes.received).anyMatch(m -> m instanceof NodeMessages.SendPlayer s && s.server().equals(members("Lobby").get(1).name()));
        // The backend sees the quit first; the player is still on the proxy.
        core.nodeEvents().onPlayer(a, new NodeMessages.PlayerEvent(lobby.id(), NodeMessages.PlayerEvent.Action.QUIT, uuid, "Alex", null, clock.now));
        assertThat(core.players().count()).isEqualTo(1);
        // Joining through another proxy replaces the session.
        core.nodeEvents().onPlayer(a, new NodeMessages.PlayerEvent(proxies.get(1).id(), action, uuid, "Alex", lobby.name(), clock.now));
        assertThat(core.players().require("Alex").proxyId()).isEqualTo(proxies.get(1).id());
        assertThat(core.players().history("Alex", 10)).hasSize(2);
        // A proxy that dies takes its players along.
        nodes.crash(proxies.get(1));
        core.players().removeOrphans();
        assertThat(core.players().count()).isZero();
    }

    @Test
    void templatesReachNodesAndFailedRolloutsRollBack() throws Exception {
        addRoot("a");
        core.templates().create(Json.read("{\"name\":\"lobby\"}", TemplateRequest.class));
        core.templates().upload("lobby", new ByteArrayInputStream(zip("motd.txt", "one")), "first", "test");
        addGroup("Lobby", "\"minServers\":1,\"maxServers\":3,\"persistent\":true,\"templates\":[\"lobby\"]");
        eventuallyRunning("Lobby", 1);
        assertThat(lastStart().templates()).anySatisfy(l -> {
            assertThat(l.name()).isEqualTo("lobby");
            assertThat(l.version()).isEqualTo(1);
        });
        core.templates().upload("lobby", new ByteArrayInputStream(zip("motd.txt", "two")), "second", "test");
        core.rollouts().deploy("lobby", 2, true);
        eventually(() -> core.rollouts().find("lobby").orElseThrow().status() == Rollout.Status.COMPLETED);
        assertThat(lastStart().templates()).anyMatch(l -> l.version() == 2);
        core.templates().upload("lobby", new ByteArrayInputStream(zip("motd.txt", "broken")), "third", "test");
        nodes.refuse = true;
        core.rollouts().deploy("lobby", 3, true);
        eventually(() -> core.rollouts().find("lobby").orElseThrow().status() == Rollout.Status.ROLLED_BACK);
        nodes.refuse = false;
        assertThat(core.templates().get("lobby").activeVersion()).isEqualTo(2);
        eventuallyRunning("Lobby", 1);
        assertThat(lastStart().templates()).anyMatch(l -> l.version() == 2);
    }

    private NodeMessages.StartInstance lastStart() {
        return List.copyOf(nodes.received).stream().filter(m -> m instanceof NodeMessages.StartInstance).map(m -> (NodeMessages.StartInstance) m)
            .reduce((a, b) -> b).orElseThrow();
    }

    private static byte[] zip(String name, String content) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    @Test
    void startsThatANodeCouldNotTakeAreNoCrashes() throws Exception {
        var root = addRoot("a");
        nodes.shuttingDown = true;
        addGroup("Lobby", "\"minServers\":1");
        eventually(() -> !members("Lobby").isEmpty() && only("Lobby").state() == InstanceState.PREPARING);
        nodes.shuttingDown = false;
        nodes.connect(root);
        eventuallyRunning("Lobby", 1);
        assertThat(only("Lobby").crashes()).isZero();
    }

    @Test
    void forcedGroupDeletionRemovesItsInstances() throws Exception {
        addRoot("a");
        addGroup("Lobby", "\"minServers\":2,\"maxServers\":2");
        eventuallyRunning("Lobby", 2);
        assertThatThrownBy(() -> core.groups().delete(InstanceKind.SERVER, "Lobby", false)).hasMessageContaining("still has 2");
        var deletion = Thread.ofVirtual().start(() -> core.groups().delete(InstanceKind.SERVER, "Lobby", true));
        eventually(() -> !deletion.isAlive());
        assertThat(core.groups().list(InstanceKind.SERVER)).isEmpty();
        assertThat(core.instanceRepository().findAll()).isEmpty();
    }

    @Test
    void recordsMetrics() {
        addRoot("a");
        addGroup("Lobby", "\"minServers\":1");
        eventuallyRunning("Lobby", 1);
        tick();
        core.monitoring().sample();
        var id = only("Lobby").id();
        assertThat(core.monitoring().history("instance", id, Duration.ofHours(1)).points()).isNotEmpty();
        assertThat(core.monitoring().history(MonitoringService.NETWORK, MonitoringService.NETWORK, Duration.ofHours(1)).points()).isNotEmpty();
    }
}
