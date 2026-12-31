package cloud.aether.controller.core;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.BackupSpec;
import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.BackupView.Reason;
import cloud.aether.api.model.BackupView.State;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.RestoreBackupRequest;
import cloud.aether.api.model.RootRequest;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.protocol.message.NodeMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The schedule and the rules of backups, against nodes that answer as the test wants. */
class BackupServiceTest {
    private final class Nodes implements NodeGateway {
        final Set<String> connected = new HashSet<>();
        final List<Object> received = new ArrayList<>();
        final Map<Class<?>, AetherException> refused = new HashMap<>();

        @Override
        public boolean isConnected(String nodeId) {
            return connected.contains(nodeId);
        }

        @Override
        public <T> CompletableFuture<T> request(String nodeId, Object message, Class<T> type, Duration timeout) {
            if (!connected.contains(nodeId)) {
                return CompletableFuture.failedFuture(new AetherException(ErrorCode.NODE_UNAVAILABLE, "The node is not connected"));
            }
            if (refused.containsKey(message.getClass())) {
                return CompletableFuture.failedFuture(refused.get(message.getClass()));
            }
            received.add(message);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public boolean send(String nodeId, Object message) {
            return true;
        }

        @Override
        public void disconnect(String nodeId, String reason) {
            connected.remove(nodeId);
        }

        <T> List<T> received(Class<T> type) {
            return received.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @TempDir
    Path directory;
    private final LifecycleTest.ManualClock clock = new LifecycleTest.ManualClock();
    private final Nodes nodes = new Nodes();
    private TestDatabase db;
    private ControllerCore core;
    private Root root;

    @BeforeEach
    void start() {
        db = new TestDatabase();
        core = new ControllerCore(db.database(), nodes, new ControllerCore.Options(CoreConfig.defaults(), SecurityConfig.defaults(),
            new SecretBox(new byte[32]), "fingerprint", "controller:7420", directory), clock);
        root = addRoot("a");
    }

    @AfterEach
    void stop() {
        core.close();
        db.close();
    }

    private Root addRoot(String name) {
        core.roots().register(new RootRequest(name, null, name + ".example.net", null, null, "eu", null, null, null, null, null, null, null));
        var added = core.view().requireRoot(name);
        nodes.connected.add(added.node().id());
        return added;
    }

    /** A server that has run on the root, with a group that makes daily backups and keeps two. */
    private Instance server(String group, String extra, InstanceState state) {
        core.groups().create(InstanceKind.SERVER, Json.read("{\"name\":\"" + group + "\",\"minecraftVersion\":\"1.21.11\",\"minServers\":0,\"persistent\":true" + extra + "}",
            GroupSpec.class));
        var created = core.instances().create(core.groups().get(InstanceKind.SERVER, group), null, false);
        return put(created, state);
    }

    private Instance put(Instance instance, InstanceState state) {
        return core.instances().mutate(instance.id(), i -> i.withPlacement(root.id(), 25565, i.version()).withState(state, clock.instant())
            .withDesired(state == InstanceState.RUNNING ? Instance.Desired.RUNNING : Instance.Desired.STOPPED)).orElseThrow();
    }

    private Instance scheduled(InstanceState state) {
        return server("Survival", ",\"backup\":{\"intervalHours\":24,\"keep\":2}", state);
    }

    private void finish(NodeMessages.CreateBackup request, String error) {
        var file = error != null ? null : new NodeMessages.BackupFile(request.backupId(), request.instanceId(), request.name(), request.kind(), request.group(),
            request.version(), "a", request.reason(), request.note(), request.exclude(), clock.instant(), clock.instant(), 100, 200, 3, "00", List.of());
        core.nodeEvents().onBackupFinished(root, new NodeMessages.BackupFinished(request.backupId(), file, error));
    }

    /** Runs the schedule and lets the node finish what it was asked for. Returns the number of new backups. */
    private int pass(String error) {
        nodes.received.clear();
        core.backups().run();
        var requests = nodes.received(NodeMessages.CreateBackup.class);
        requests.forEach(r -> finish(r, error));
        return requests.size();
    }

    private List<AlertView> alerts() {
        return core.monitoring().openAlerts().stream().filter(a -> a.rule().equals(BackupService.ALERT)).toList();
    }

    @Test
    void countsTheHoursOnTheWallClock() {
        var berlin = ZoneId.of("Europe/Berlin");
        var daily = new BackupSpec(24, "04:00", null, null);
        assertThat(BackupService.lastSlot(Instant.parse("2027-01-10T02:59:59Z"), berlin, daily)).isEqualTo("2027-01-09T03:00:00Z");
        assertThat(BackupService.lastSlot(Instant.parse("2027-01-10T03:00:00Z"), berlin, daily)).isEqualTo("2027-01-10T03:00:00Z");
        assertThat(BackupService.lastSlot(Instant.parse("2027-07-10T12:00:00Z"), berlin, daily)).as("summer time").isEqualTo("2027-07-10T02:00:00Z");
        assertThat(BackupService.lastSlot(Instant.parse("2027-01-10T12:30:00Z"), berlin, new BackupSpec(6, "04:00", null, null))).isEqualTo("2027-01-10T09:00:00Z");
        // 2027-01-04 is a Monday.
        assertThat(BackupService.lastSlot(Instant.parse("2027-01-10T12:30:00Z"), berlin, new BackupSpec(168, "04:00", null, null))).isEqualTo("2027-01-04T03:00:00Z");
        // 02:30 does not exist on this day.
        var skipped = BackupService.lastSlot(Instant.parse("2027-03-28T01:10:00Z"), berlin, new BackupSpec(24, "02:30", null, null));
        assertThat(skipped).isBeforeOrEqualTo("2027-03-28T01:10:00Z");
    }

    @Test
    void backsUpOnScheduleAndKeepsTheNewest() {
        var server = scheduled(InstanceState.RUNNING);
        assertThat(pass(null)).as("nothing is due since the server was created").isZero();
        for (int day = 0; day < 4; day++) {
            clock.advance(24 * 3600);
            assertThat(pass(null)).as("day " + day).isEqualTo(1);
            assertThat(pass(null)).isZero();
        }
        assertThat(core.backups().list(server)).hasSize(2).allMatch(b -> b.reason() == Reason.SCHEDULED && b.state() == State.READY);
        var manual = core.backups().create(server, "keep me");
        finish(nodes.received(NodeMessages.CreateBackup.class).getLast(), null);
        clock.advance(24 * 3600);
        pass(null);
        pass(null);
        assertThat(core.backups().list(server)).extracting(BackupView::id).hasSize(3).contains(manual.id());
    }

    @Test
    void doesNotCopyAStoppedServerAgainAndAgain() {
        var server = scheduled(InstanceState.STOPPED);
        clock.advance(24 * 3600);
        assertThat(pass(null)).isEqualTo(1);
        clock.advance(24 * 3600);
        assertThat(pass(null)).as("nothing has changed").isZero();
        put(server, InstanceState.RUNNING);
        clock.advance(60);
        put(server, InstanceState.STOPPED);
        assertThat(pass(null)).as("it has run since").isEqualTo(1);
    }

    @Test
    void reportsFailuresAndTriesAgain() {
        var server = scheduled(InstanceState.RUNNING);
        clock.advance(24 * 3600);
        assertThat(pass("disk full")).isEqualTo(1);
        assertThat(alerts()).singleElement().satisfies(a -> assertThat(a.message()).contains("disk full"));
        assertThat(pass(null)).as("not at once").isZero();
        clock.advance(3601);
        assertThat(pass("still full")).isEqualTo(1);
        assertThat(core.backups().list(server)).as("one entry for all attempts").singleElement().satisfies(b -> assertThat(b.error()).isEqualTo("still full"));
        clock.advance(3601);
        assertThat(pass(null)).isEqualTo(1);
        assertThat(alerts()).isEmpty();
        assertThat(core.backups().list(server)).singleElement().matches(b -> b.state() == State.READY);

        nodes.refused.put(NodeMessages.CreateBackup.class, new AetherException(ErrorCode.UNSUPPORTED, "Request 'backup.create' is not supported by this version"));
        clock.advance(24 * 3600);
        pass(null);
        assertThat(alerts()).singleElement().satisfies(a -> assertThat(a.message()).contains("too old for backups"));
        var group = core.groups().get(InstanceKind.SERVER, "Survival");
        var spec = Json.read(Json.write(group).replace("\"intervalHours\":24", "\"intervalHours\":0"), GroupSpec.class);
        core.groups().update(InstanceKind.SERVER, "Survival", spec);
        core.backups().run();
        assertThat(alerts()).as("without a schedule nothing is missing").isEmpty();
    }

    @Test
    void waitsForServersAndNodesThatAreNotReady() {
        var server = scheduled(InstanceState.STARTING);
        clock.advance(24 * 3600);
        assertThat(pass(null)).isZero();
        put(server, InstanceState.RUNNING);
        nodes.connected.clear();
        assertThat(pass(null)).isZero();
        assertThat(core.backups().list()).isEmpty();
        nodes.connected.add(root.node().id());
        assertThat(pass(null)).isEqualTo(1);
    }

    @Test
    void refusesWhatCannotWork() {
        core.groups().create(InstanceKind.SERVER, Json.read("{\"name\":\"Lobby\",\"minecraftVersion\":\"26.3\",\"minServers\":0}", GroupSpec.class));
        var dynamic = core.instances().create(core.groups().get(InstanceKind.SERVER, "Lobby"), null, false);
        assertThatThrownBy(() -> core.backups().create(dynamic, null)).hasMessageContaining("not persistent");
        var server = server("Survival", "", InstanceState.RUNNING);
        nodes.connected.clear();
        assertThatThrownBy(() -> core.backups().create(server, null)).hasMessageContaining("not connected");
        assertThat(core.backups().list()).as("no entry for what never began").isEmpty();
        nodes.connected.add(root.node().id());
        var backup = core.backups().create(server, null);
        assertThatThrownBy(() -> core.backups().create(server, null)).hasMessageContaining("is being made");
        assertThatThrownBy(() -> core.backups().delete(backup.id())).hasMessageContaining("is being made");
        finish(nodes.received(NodeMessages.CreateBackup.class).getFirst(), null);
        var request = new RestoreBackupRequest(null, null);
        assertThatThrownBy(() -> core.backups().restore(backup.id(), request)).hasMessageContaining("Stop Survival-1 first");
        assertThatThrownBy(() -> core.backups().restore(backup.id(), new RestoreBackupRequest("Lobby-1", null))).hasMessageContaining("not persistent");
        put(server, InstanceState.STOPPED);
        var group = core.groups().get(InstanceKind.SERVER, "Survival");
        core.groups().update(InstanceKind.SERVER, "Survival", Json.read(Json.write(group).replace("1.21.11", "1.21.8"), GroupSpec.class));
        assertThatThrownBy(() -> core.backups().restore(backup.id(), request)).hasMessageContaining("newer version");
        core.groups().update(InstanceKind.SERVER, "Survival", Json.read(Json.write(group).replace("\"persistent\":true", "\"persistent\":false"), GroupSpec.class), true);
        assertThatThrownBy(() -> core.backups().restore(backup.id(), request)).as("the next start would move the restored files away").hasMessageContaining("not persistent");
        core.groups().update(InstanceKind.SERVER, "Survival", group);

        nodes.refused.put(NodeMessages.RestoreBackup.class, new AetherException(ErrorCode.NODE_UNAVAILABLE, "The node is shutting down"));
        assertThatThrownBy(() -> core.backups().restore(backup.id(), request)).hasMessageContaining("shutting down");
        assertThat(core.backups().list()).singleElement().matches(b -> b.state() == State.READY && b.restoredAt() == null && b.restoringTo() == null);
    }

    @Test
    void saysWhereTheFilesAreWhenAnotherRootCannotReadThem() {
        var server = server("Survival", ",\"maxServers\":2", InstanceState.STOPPED);
        var backup = core.backups().create(server, null);
        finish(nodes.received(NodeMessages.CreateBackup.class).getFirst(), null);
        var other = addRoot("b");
        var target = core.instances().create(core.groups().get(InstanceKind.SERVER, "Survival"), other.id(), false);
        nodes.refused.put(NodeMessages.RestoreBackup.class, AetherException.notFound("Files of backup", backup.id()));
        assertThatThrownBy(() -> core.backups().restore(backup.id(), new RestoreBackupRequest(target.name(), null)))
            .hasMessageContaining("lies on root a").hasMessageContaining("belongs to root b");
        nodes.refused.clear();
        core.backups().restore(backup.id(), new RestoreBackupRequest(target.name(), false));
        core.nodeEvents().onBackupRestored(root, new NodeMessages.BackupRestored(backup.id(), target.id(), null));
        assertThat(core.backups().get(backup.id()).state()).as("only the root of the target may report").isEqualTo(State.RESTORING);
        core.nodeEvents().onBackupRestored(other, new NodeMessages.BackupRestored(backup.id(), target.id(), null));
        assertThat(core.backups().get(backup.id())).matches(b -> b.state() == State.READY && b.restoredAt() != null);
    }

    @Test
    void aRootCannotTouchBackupsOfAnother() {
        var server = server("Survival", "", InstanceState.STOPPED);
        var backup = core.backups().create(server, null);
        var other = addRoot("b");
        core.nodeEvents().onBackupFinished(other, new NodeMessages.BackupFinished(backup.id(), null, "lie"));
        assertThat(core.backups().get(backup.id()).state()).isEqualTo(State.RUNNING);
    }
}
