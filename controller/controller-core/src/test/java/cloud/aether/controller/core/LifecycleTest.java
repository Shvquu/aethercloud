package cloud.aether.controller.core;

import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.GroupBuilder;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceStats;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.PlayerMessage;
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
import cloud.aether.protocol.CloudCalls;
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
        /** An agent of version 1.0, which knows neither KeepFiles nor SetFilesAside. */
        volatile boolean outdated;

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
            if (outdated && (message instanceof NodeMessages.KeepFiles || message instanceof NodeMessages.SetFilesAside)) {
                return CompletableFuture.failedFuture(new AetherException(ErrorCode.UNSUPPORTED, "not supported by this version"));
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

    private void setPersistent(String group, boolean persistent, boolean confirmed) {
        var tree = (tools.jackson.databind.node.ObjectNode) Json.tree(core.groups().get(InstanceKind.SERVER, group));
        core.groups().update(InstanceKind.SERVER, group, Json.read(tree.put("persistent", persistent).toString(), GroupSpec.class), confirmed);
    }

    /** A copy, because workers may add to the list at the same time. */
    private List<Object> received() {
        return List.copyOf(nodes.received);
    }

    @Test
    void runningServersKeepTheirFilesWhenTheirGroupBecomesPersistent() {
        var a = addRoot("a");
        addRoot("b");
        addGroup("Survival", "\"minServers\":1");
        eventuallyRunning("Survival", 1);
        var before = only("Survival");
        setPersistent("Survival", true, false);
        assertThat(received()).contains(new NodeMessages.KeepFiles(before.id()));
        assertThat(only("Survival")).isEqualTo(before.withPersistence(true, true));
        core.instances().restart(before);
        eventually(() -> received().stream().filter(NodeMessages.StartInstance.class::isInstance).count() == 2);
        eventuallyRunning("Survival", 1);
        assertThat(lastStart().persistent()).isTrue();
        assertThat(only("Survival").id()).isEqualTo(before.id());
        assertThat(only("Survival").rootId()).isEqualTo(before.rootId());
        // As persistent as if it had always been: it waits for its root.
        var root = core.view().requireRoot(before.rootId());
        nodes.lose(root);
        eventually(() -> only("Survival").state() == InstanceState.LOST);
        for (int i = 0; i < 60; i++) {
            tick();
        }
        assertThat(only("Survival").id()).isEqualTo(before.id());
        assertThat(a).isNotNull();
    }

    @Test
    void aServerThatWasUnreachableIsKeptBeforeItIsStopped() {
        var a = addRoot("a");
        addGroup("Survival", "\"minServers\":1,\"recovery\":{\"onRootFailure\":\"WAIT\"}");
        eventuallyRunning("Survival", 1);
        var server = only("Survival");
        nodes.lose(a);
        eventually(() -> only("Survival").state() == InstanceState.LOST);
        setPersistent("Survival", true, false);
        core.instances().restart(server);
        tick();
        assertThat(only("Survival").persistent()).as("nobody has told the node yet").isFalse();
        nodes.received.clear();
        nodes.connect(a);
        eventually(() -> received().stream().anyMatch(NodeMessages.StartInstance.class::isInstance));
        var order = received().stream().map(Object::getClass).toList();
        assertThat(order.indexOf(NodeMessages.KeepFiles.class)).isNotNegative().isLessThan(order.indexOf(NodeMessages.StopInstance.class));
        assertThat(lastStart().persistent()).isTrue();
    }

    @Test
    void stoppedServersFollowAGroupThatBecomesPersistent() {
        addRoot("a");
        addGroup("Survival", "\"maxServers\":2");
        var server = core.instances().create(InstanceKind.SERVER, new CreateInstanceRequest("Survival", null, 1, true)).getFirst();
        eventuallyRunning("Survival", 1);
        core.instances().stop(server, false);
        eventually(() -> only("Survival").state() == InstanceState.STOPPED);
        setPersistent("Survival", true, false);
        eventually(() -> only("Survival").persistent());
        core.instances().start(server);
        eventuallyRunning("Survival", 1);
        assertThat(lastStart().persistent()).isTrue();
    }

    @Test
    void filesAreSetAsideBeforeTheNextStartWhenAGroupIsNoLongerPersistent() {
        addRoot("a");
        addGroup("Survival", "\"minServers\":1,\"persistent\":true,\"maxServers\":3");
        eventuallyRunning("Survival", 1);
        var server = only("Survival");
        assertThatThrownBy(() -> setPersistent("Survival", false, false)).hasMessageContaining("setFilesAside=true").hasMessageContaining("1 of its instances");
        assertThat(core.groups().get(InstanceKind.SERVER, "Survival").persistent()).isTrue();
        setPersistent("Survival", false, true);
        for (int i = 0; i < 10; i++) {
            tick();
        }
        assertThat(only("Survival")).as("nothing happens before the next start").isEqualTo(server);
        // Neither a drain nor a smaller group may delete what is still there.
        core.roots().setState("a", RootState.DRAINING);
        tick();
        tick();
        assertThat(only("Survival")).isEqualTo(server);
        core.roots().setState("a", RootState.ENABLED);
        core.groups().setManualCount(InstanceKind.SERVER, "Survival", 0);
        tick();
        tick();
        assertThat(only("Survival")).isEqualTo(server);
        core.groups().setManualCount(InstanceKind.SERVER, "Survival", null);

        nodes.received.clear();
        core.instances().restart(server);
        eventually(() -> received().stream().anyMatch(NodeMessages.StartInstance.class::isInstance));
        var order = received().stream().map(Object::getClass).toList();
        assertThat(received()).contains(new NodeMessages.SetFilesAside(server.id(), server.name()));
        assertThat(order.indexOf(NodeMessages.SetFilesAside.class)).isLessThan(order.indexOf(NodeMessages.StartInstance.class));
        assertThat(lastStart().persistent()).isFalse();
        eventuallyRunning("Survival", 1);
        assertThat(only("Survival").persistent()).isFalse();
        assertThat(received()).noneMatch(NodeMessages.DeleteInstance.class::isInstance);
    }

    @Test
    void aSwitchBackBeforeTheNextStartChangesNothing() {
        addRoot("a");
        addGroup("Survival", "\"minServers\":1,\"persistent\":true");
        eventuallyRunning("Survival", 1);
        var server = only("Survival");
        setPersistent("Survival", false, true);
        tick();
        setPersistent("Survival", true, false);
        core.instances().restart(server);
        eventually(() -> received().stream().filter(NodeMessages.StartInstance.class::isInstance).count() == 2);
        assertThat(lastStart().persistent()).isTrue();
        assertThat(received()).noneMatch(NodeMessages.SetFilesAside.class::isInstance);
    }

    @Test
    void aLostServerThatStillHasFilesIsNotReplaced() {
        var a = addRoot("a");
        addRoot("b");
        addGroup("Survival", "\"minServers\":1,\"persistent\":true,\"placement\":{\"roots\":[\"a\"]}");
        eventuallyRunning("Survival", 1);
        var server = only("Survival");
        setPersistent("Survival", false, true);
        nodes.lose(a);
        eventually(() -> only("Survival").state() == InstanceState.LOST);
        for (int i = 0; i < 60; i++) {
            tick();
        }
        assertThat(only("Survival").id()).isEqualTo(server.id());
        assertThat(only("Survival").persistent()).isTrue();
    }

    @Test
    void agentsThatCannotKeepFilesPreventTheSwitch() {
        var a = addRoot("a");
        addGroup("Survival", "\"minServers\":1");
        eventuallyRunning("Survival", 1);
        nodes.outdated = true;
        assertThatThrownBy(() -> setPersistent("Survival", true, false)).hasMessageContaining("node agent on a is too old");
        assertThat(core.groups().get(InstanceKind.SERVER, "Survival").persistent()).isFalse();
        // One that was away during the switch must not block the server for ever.
        nodes.lose(a);
        eventually(() -> only("Survival").state() == InstanceState.LOST);
        setPersistent("Survival", true, false);
        nodes.connect(a);
        core.instances().restart(only("Survival"));
        eventually(() -> received().stream().filter(NodeMessages.StartInstance.class::isInstance).count() == 2);
        assertThat(lastStart().persistent()).isTrue();
        // The other direction waits for the upgrade, and says so.
        setPersistent("Survival", false, true);
        core.instances().restart(only("Survival"));
        eventually(() -> only("Survival").lastError() != null && only("Survival").lastError().contains("Upgrade the node agent on a"));
        assertThat(only("Survival").persistent()).isTrue();
        nodes.outdated = false;
        eventuallyRunning("Survival", 1);
        assertThat(lastStart().persistent()).isFalse();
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

    // ---- PlayerAPI, ServerAPI and GroupAPI -----------------------------------------------------------------------

    /** The APIs as a plugin on {@code source} has them. */
    private CloudCalls plugin(Instance source) {
        return new CloudCalls((operation, arguments) -> CompletableFuture.supplyAsync(() -> core.api().call(source, operation, arguments)));
    }

    private static void refused(CompletableFuture<?> call, ErrorCode code, String text) {
        assertThatThrownBy(call::join).satisfies(e -> {
            assertThat(AetherException.unwrap(e)).isInstanceOfSatisfying(AetherException.class, a -> assertThat(a.code()).isEqualTo(code));
            assertThat(AetherException.unwrap(e)).hasMessageContaining(text);
        });
    }

    @Test
    void pluginsHaveThePermissionsOfTheirGroup() {
        addRoot("eu");
        addGroup("Lobby", "\"minServers\":1,\"maxServers\":3,\"variables\":{\"password\":\"secret\"}");
        eventuallyRunning("Lobby", 1);
        var lobby = plugin(only("Lobby"));
        assertThat(lobby.servers().list().join()).singleElement().satisfies(s -> assertThat(s.name()).isEqualTo("Lobby-1"));
        assertThat(lobby.players().list().join()).isEmpty();
        assertThat(lobby.players().find("Nobody").join()).isEmpty();
        assertThat(lobby.servers().find("Nothing").join()).isEmpty();
        refused(lobby.groups().list(), ErrorCode.FORBIDDEN, "groups.read");
        refused(lobby.servers().stop("Lobby-1"), ErrorCode.FORBIDDEN, "plugin-permissions");
        refused(lobby.servers().logs("Lobby-1", 10), ErrorCode.FORBIDDEN, "instances.console");
        refused(lobby.players().broadcast(PlayerMessage.chat("x")), ErrorCode.FORBIDDEN, "players.write");
        assertThat(only("Lobby").state()).isEqualTo(InstanceState.RUNNING);

        core.groups().update(InstanceKind.SERVER, "Lobby", core.groups().find("Lobby").edit().pluginPermissions("groups.*", "instances.write").build());
        // It applies at once. Nobody can give more than they have, not even through another group.
        assertThat(lobby.groups().find("lobby").join().orElseThrow().variables()).containsEntry("password", "secret");
        refused(lobby.groups().edit("Lobby", g -> g.pluginPermissions("groups.*", "instances.write", "players.write")), ErrorCode.FORBIDDEN, "players.write");
        refused(lobby.groups().create(GroupBuilder.server("Evil", "26.3").pluginPermissions("*").build()), ErrorCode.FORBIDDEN, "'*'");
        assertThat(lobby.groups().create(GroupBuilder.server("Fine", "26.3").pluginPermissions("groups.read").build()).join().name()).isEqualTo("Fine");
        refused(lobby.servers().list(), ErrorCode.FORBIDDEN, "instances.read");
        assertThatThrownBy(() -> core.api().call(only("Lobby"), "users.create", null)).hasMessageContaining("does not know");
    }

    @Test
    void groupsAreEditedFieldByField() {
        addRoot("eu");
        addGroup("Admin", "\"minServers\":1,\"pluginPermissions\":[\"*\"]");
        addGroup("Game", "\"minServers\":0,\"maxServers\":4,\"variables\":{\"mode\":\"solo\"}");
        eventuallyRunning("Admin", 1);
        var api = plugin(only("Admin"));
        var changed = api.groups().edit("Game", group -> {
            // Somebody else changes the group after this plugin has read it.
            core.groups().update(InstanceKind.SERVER, "Game", core.groups().find("Game").edit().priority(9).variable("other", "x").build());
            group.instances(2, 6).variable("mode", null).message("kicked", "<red>Out").description("Games");
        }).join();
        assertThat(changed).isEqualTo(core.groups().find("Game"));
        assertThat(changed.maxServers()).isEqualTo(6);
        assertThat(changed.priority()).isEqualTo(9);
        assertThat(changed.variables()).containsExactly(Map.entry("other", "x"));
        assertThat(changed.messages()).containsEntry("kicked", "<red>Out");
        eventuallyRunning("Game", 2);
        refused(api.groups().edit("Game", g -> g.instances(5, 2)), ErrorCode.INVALID_REQUEST, "min-servers");
        refused(api.groups().edit("Nothing", g -> g.priority(1)), ErrorCode.NOT_FOUND, "Nothing");
        assertThat(api.groups().setMaintenance("Game", true).join().maintenance()).isTrue();
        assertThat(api.groups().setServerCount("Game", 3).join().scaling().manualCount()).isEqualTo(3);
        assertThat(api.groups().setServerCount("Game", null).join().scaling().manualCount()).isNull();
        assertThat(api.groups().setVariable("Game", "mode", "duels").join().variables()).containsEntry("mode", "duels");
        refused(api.groups().delete("Game", false), ErrorCode.CONFLICT, "still has");
        var entries = core.audit().find(null, null, null, 50).items();
        assertThat(entries).anySatisfy(e -> {
            assertThat(e.action()).isEqualTo("groups.patch");
            assertThat(e.actor()).isEqualTo("Admin-1");
            assertThat(e.target()).isEqualTo("Game");
            assertThat(e.details().toString()).contains("variables").doesNotContain("duels");
        });
    }

    @Test
    void pluginsControlServersAndPlayers() {
        var root = addRoot("eu");
        addGroup("Admin", "\"minServers\":1,\"pluginPermissions\":[\"*\"]");
        addGroup("Game", "\"minServers\":0,\"maxServers\":4");
        core.groups().create(InstanceKind.PROXY, Json.read("{\"name\":\"Proxy\",\"type\":\"VELOCITY\",\"minServers\":1}", GroupSpec.class));
        eventuallyRunning("Admin", 1);
        eventuallyRunning("Proxy", 1);
        var api = plugin(only("Admin"));
        assertThat(api.servers().create("Game").join().group()).isEqualTo("Game");
        eventuallyRunning("Game", 1);
        assertThat(api.servers().setMaintenance("Game-1", true).join().maintenance()).isTrue();
        assertThat(api.servers().inGroup("game").join()).hasSize(1);
        assertThat(api.servers().list().join()).hasSize(3);
        assertThat(api.servers().backups("Game-1").join()).isEmpty();
        api.servers().command("Game-1", "say hi").join();
        assertThat(nodes.received).contains(new NodeMessages.ConsoleCommand(only("Game").id(), "say hi"));

        var proxy = only("Proxy");
        var alex = UUID.randomUUID();
        var bo = UUID.randomUUID();
        core.nodeEvents().onPlayer(root, new NodeMessages.PlayerEvent(proxy.id(), NodeMessages.PlayerEvent.Action.JOIN, alex, "Alex", "Admin-1", clock.now));
        // Bo has joined the server without a proxy.
        core.nodeEvents().onPlayer(root, new NodeMessages.PlayerEvent(only("Game").id(), NodeMessages.PlayerEvent.Action.JOIN, bo, "Bo", null, clock.now));
        assertThat(api.players().list().join()).extracting(p -> p.name()).containsExactly("Alex", "Bo");
        assertThat(api.players().onServer("Game-1").join()).extracting(p -> p.name()).containsExactly("Bo");
        assertThat(api.players().inGroup("Proxy").join()).extracting(p -> p.name()).containsExactly("Alex");
        assertThat(api.players().find(alex).join()).isPresent();
        assertThat(api.players().history("alex", 10).join()).hasSize(1);
        var message = PlayerMessage.title("Hello", null);
        assertThat(api.players().broadcast(message).join()).isEqualTo(2);
        assertThat(nodes.received).contains(new NodeMessages.ShowMessage(proxy.id(), List.of(alex), message),
            new NodeMessages.ShowMessage(only("Game").id(), List.of(bo), message));
        assertThat(api.players().broadcastToGroup("Game", message).join()).isEqualTo(1);
        assertThat(api.players().broadcastToServer("Admin-1", message).join()).isEqualTo(1);
        refused(api.players().message("Alex", new PlayerMessage(null, null, null)), ErrorCode.INVALID_REQUEST, "chat");
        refused(api.players().message("Nobody", message), ErrorCode.NOT_FOUND, "Nobody");
        api.players().sendToGroup("Alex", "game").join();
        assertThat(nodes.received).contains(new NodeMessages.SendPlayer(proxy.id(), alex, "Game-1", "Game"));
        refused(api.players().send("Bo", "Admin-1"), ErrorCode.CONFLICT, "not connected through");
        api.players().kick("Bo", "Bye").join();
        assertThat(nodes.received).contains(new NodeMessages.KickPlayer(only("Game").id(), bo, "Bye"));
        assertThat(api.servers().delete("Game-1").join().name()).isEqualTo("Game-1");
        eventually(() -> members("Game").isEmpty());
        refused(api.players().sendToGroup("Alex", "Game"), ErrorCode.CONFLICT, "No server of group");
    }

    @Test
    void aNodeSpeaksOnlyForItsOwnServers() {
        addRoot("eu");
        var other = addRoot("us");
        addGroup("Admin", "\"minServers\":1,\"pluginPermissions\":[\"*\"],\"placement\":{\"roots\":[\"eu\"]}");
        eventuallyRunning("Admin", 1);
        var call = new NodeMessages.CloudCall(only("Admin").id(), CloudCalls.GROUPS_LIST, null);
        assertThat(core.nodeEvents().onCloudCall(core.view().requireRoot("eu"), call).value()).hasSize(1);
        assertThatThrownBy(() -> core.nodeEvents().onCloudCall(other, call)).hasMessageContaining("Instance");
    }
}
