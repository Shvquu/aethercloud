package cloud.aether.e2e;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.RestoreBackupRequest;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.Instance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Backups of real processes, through controller and node, also when something fails in the middle. */
@Timeout(180)
class BackupTest {
    private static final String GROUP = "\"minecraftVersion\":\"26.3\",\"persistent\":true,\"maxServers\":3,\"memory\":{\"min\":128,\"max\":128},"
        + "\"stopTimeoutSeconds\":10,\"startupTimeoutSeconds\":40}";

    @TempDir(cleanup = CleanupMode.NEVER)
    Path directory;
    private Cluster cluster;
    private Instance server;

    @BeforeEach
    void start() throws Exception {
        cluster = new Cluster(directory);
        cluster.addNode("eu");
        cluster.group(InstanceKind.SERVER, "{\"name\":\"Survival\",\"minServers\":1," + GROUP);
        server = cluster.awaitRunning("Survival", 1).getFirst();
        Files.createDirectories(files(server).resolve("logs"));
        Files.writeString(files(server).resolve("logs/latest.log"), "log");
        Files.writeString(files(server).resolve("world.dat"), "first");
    }

    @AfterEach
    void stop() throws Exception {
        cluster.close();
    }

    private Path files(Instance instance) {
        return cluster.nodeDirectory("eu").resolve("instances/" + instance.id());
    }

    private Path archive(BackupView backup) {
        return cluster.nodeDirectory("eu").resolve("backups/" + backup.instanceId() + "/" + backup.id() + ".zip");
    }

    private BackupView get(BackupView backup) {
        return cluster.core.backups().get(backup.id());
    }

    private BackupView finished(BackupView backup) throws InterruptedException {
        cluster.await(() -> get(backup).state() != BackupView.State.RUNNING && get(backup).state() != BackupView.State.RESTORING);
        return get(backup);
    }

    private Instance current(Instance instance) {
        return cluster.core.instanceRepository().find(instance.id()).orElseThrow();
    }

    private void stopServer(Instance instance) throws InterruptedException {
        cluster.core.instances().stop(instance, false);
        cluster.await(() -> current(instance).state() == InstanceState.STOPPED);
    }

    private void awaitNode(NodeStatus status) throws InterruptedException {
        cluster.await(() -> (cluster.core.state().status(cluster.core.view().requireRoot("eu")) == NodeStatus.ONLINE) == (status == NodeStatus.ONLINE));
    }

    @Test
    void savesARunningServerAndRestoresIt() throws Exception {
        var backup = finished(cluster.core.backups().create(server, "before the event"));
        assertThat(backup.error()).isNull();
        assertThat(backup.state()).isEqualTo(BackupView.State.READY);
        assertThat(backup.warnings()).isEmpty();
        assertThat(backup.note()).isEqualTo("before the event");
        assertThat(backup.version()).isEqualTo("26.3");
        assertThat(backup.sizeBytes()).isEqualTo(Files.size(archive(backup)));
        assertThat(cluster.log(server)).containsSubsequence("[12:00:00 INFO]: Automatic saving is now disabled", "[12:00:00 INFO]: System chat: Saved the game",
            "[12:00:00 INFO]: Automatic saving is now enabled");
        assertThat(current(server).state()).as("it kept running").isEqualTo(InstanceState.RUNNING);

        Files.writeString(files(server).resolve("world.dat"), "second");
        Files.writeString(files(server).resolve("new.dat"), "new");
        assertThatThrownBy(() -> cluster.core.backups().restore(backup.id(), new RestoreBackupRequest(null, null))).hasMessageContaining("Stop Survival-1 first");
        stopServer(server);
        cluster.core.backups().restore(backup.id(), new RestoreBackupRequest(null, null));
        var restored = finished(backup);
        assertThat(restored.error()).isNull();
        assertThat(restored.restoredAt()).isNotNull();
        assertThat(files(server).resolve("world.dat")).hasContent("first");
        assertThat(files(server).resolve("world/saved.txt")).as("the server wrote its world before it was copied").exists();
        assertThat(files(server).resolve("new.dat")).doesNotExist();
        assertThat(files(server).resolve("logs/latest.log")).as("what backups leave out stays").hasContent("log");
        assertThat(cluster.nodeDirectory("eu").resolve("restoring")).isEmptyDirectory();
        // The step can be undone.
        var before = cluster.core.backups().list(server).getFirst();
        assertThat(before.reason()).isEqualTo(BackupView.Reason.BEFORE_RESTORE);
        cluster.core.backups().restore(before.id(), new RestoreBackupRequest(null, false));
        assertThat(finished(before).error()).isNull();
        assertThat(files(server).resolve("world.dat")).hasContent("second");
        cluster.core.instances().start(server);
        cluster.awaitRunning("Survival", 1);
        cluster.core.backups().delete(backup.id());
        assertThat(archive(backup)).doesNotExist();
        assertThat(cluster.core.backups().list(server)).extracting(BackupView::id).containsExactly(before.id());
    }

    @Test
    void backupsOutliveTheirServer() throws Exception {
        var backup = finished(cluster.core.backups().create(server, null));
        cluster.core.groups().delete(InstanceKind.SERVER, "Survival", true);
        assertThat(files(server)).doesNotExist();
        cluster.group(InstanceKind.SERVER, "{\"name\":\"New\",\"minServers\":0," + GROUP);
        var target = cluster.core.instances().create(InstanceKind.SERVER, new CreateInstanceRequest("New", null, 1, false)).getFirst();
        assertThatThrownBy(() -> cluster.core.backups().restore(backup.id(), new RestoreBackupRequest(null, null))).hasMessageContaining("Survival-1 was deleted");
        cluster.core.backups().restore(backup.id(), new RestoreBackupRequest("New-1", null));
        assertThat(finished(backup).error()).isNull();
        assertThat(files(target).resolve("world.dat")).hasContent("first");
        assertThat(cluster.core.backups().list()).as("there was nothing to keep").hasSize(1);
        cluster.core.instances().start(target);
        cluster.awaitRunning("New", 1);
        assertThat(files(target).resolve("world.dat")).hasContent("first");
    }

    @Test
    void anAgentThatStopsDuringABackupLeavesTheServerSaving() throws Exception {
        Files.createFile(files(server).resolve("hold-save"));
        var backup = cluster.core.backups().create(server, null);
        cluster.await(() -> cluster.log(server).contains("[12:00:00 INFO]: Saving the game (this may take a moment!)"));
        assertThatThrownBy(() -> cluster.core.backups().create(server, null)).hasMessageContaining("is being made");
        cluster.stopNode("eu");
        awaitNode(NodeStatus.UNREACHABLE);
        cluster.startNode("eu");
        assertThat(finished(backup).state()).isEqualTo(BackupView.State.FAILED);
        cluster.await(() -> cluster.log(server).contains("[12:00:00 INFO]: Automatic saving is now enabled"));
        assertThat(archive(backup)).doesNotExist();
        Files.delete(files(server).resolve("hold-save"));
        // Commands go through the plugin now, because the new agent does not have the console input.
        cluster.await(() -> cluster.core.state().stats(server.id()).filter(s -> s.heapMaxMb() > 0).isPresent());
        assertThat(finished(cluster.core.backups().create(server, null)).warnings()).isEmpty();
    }

    @Test
    void anAgentThatDiedDuringABackupSwitchesSavingOnAgain() throws Exception {
        cluster.stopNode("eu");
        awaitNode(NodeStatus.UNREACHABLE);
        // What is left when the process is killed.
        var data = cluster.nodeDirectory("eu");
        Files.createDirectories(data.resolve("saving-paused"));
        Files.createFile(data.resolve("saving-paused/" + server.id()));
        var left = Files.createDirectories(data.resolve("backups/" + server.id()));
        Files.writeString(left.resolve("bkp_1.zip.part"), "half");
        Files.writeString(left.resolve("bkp_2.zip"), "without description");
        cluster.startNode("eu");
        cluster.await(() -> cluster.log(server).contains("[12:00:00 INFO]: Automatic saving is now enabled"));
        cluster.await(() -> !Files.exists(data.resolve("saving-paused/" + server.id())));
        assertThat(left).doesNotExist();
    }

    @Test
    void aRestoreThatWasInterruptedIsCompleted() throws Exception {
        stopServer(server);
        cluster.stopNode("eu");
        awaitNode(NodeStatus.UNREACHABLE);
        var work = Files.createDirectories(cluster.nodeDirectory("eu").resolve("restoring/" + server.id()));
        Files.writeString(work.resolve("restore.json"), "{\"backupId\":\"bkp_1\",\"instanceId\":\"" + server.id() + "\",\"exclude\":[\"logs/**\"]}");
        // The old files are out of the way, and the new ones not yet in place.
        Files.move(files(server), work.resolve("old"));
        Files.createDirectories(work.resolve("new"));
        Files.writeString(work.resolve("new/world.dat"), "restored");
        cluster.startNode("eu");
        assertThat(files(server).resolve("world.dat")).hasContent("restored");
        assertThat(files(server).resolve("logs/latest.log")).hasContent("log");
        assertThat(work).doesNotExist();

        cluster.stopNode("eu");
        awaitNode(NodeStatus.UNREACHABLE);
        // Not all files were unpacked, so nothing is replaced.
        Files.createDirectories(work.resolve("unpacking"));
        Files.writeString(work.resolve("restore.json"), "{\"backupId\":\"bkp_1\",\"instanceId\":\"" + server.id() + "\",\"exclude\":[]}");
        cluster.startNode("eu");
        assertThat(files(server).resolve("world.dat")).hasContent("restored");
        assertThat(work).doesNotExist();
    }

    @Test
    void stoppingAndDeletingAServerEndsItsBackup() throws Exception {
        Files.createFile(files(server).resolve("hold-save"));
        var backup = cluster.core.backups().create(server, null);
        cluster.await(() -> cluster.log(server).contains("[12:00:00 INFO]: Saving the game (this may take a moment!)"));
        stopServer(server);
        assertThat(finished(backup).error()).contains("started or stopped during the backup");
        cluster.core.instances().start(server);
        cluster.awaitRunning("Survival", 1);
        var second = cluster.core.backups().create(server, null);
        cluster.core.groups().delete(InstanceKind.SERVER, "Survival", true);
        assertThat(finished(second).state()).isEqualTo(BackupView.State.FAILED);
        assertThat(files(server)).doesNotExist();
    }

    @Test
    void theListFollowsTheFiles() throws Exception {
        var lost = finished(cluster.core.backups().create(server, null));
        var forgotten = finished(cluster.core.backups().create(server, "still there"));
        cluster.stopNode("eu");
        awaitNode(NodeStatus.UNREACHABLE);
        Files.delete(archive(lost));
        cluster.db.database().jdbc().sql("DELETE FROM backups WHERE id = :id").param("id", forgotten.id()).update();
        cluster.startNode("eu");
        cluster.await(() -> cluster.core.backups().list().size() == 2 && get(lost).state() == BackupView.State.FAILED);
        assertThat(get(lost).error()).contains("missing");
        assertThat(get(forgotten)).usingRecursiveComparison().ignoringFields("createdAt").isEqualTo(forgotten);
        for (var backup : List.of(lost, forgotten)) {
            cluster.core.backups().delete(backup.id());
        }
        assertThat(cluster.core.backups().list()).isEmpty();
    }

    @Test
    void refusesDamagedArchivesAndKeepsTheFiles() throws Exception {
        var backup = finished(cluster.core.backups().create(server, null));
        stopServer(server);
        var data = Files.readAllBytes(archive(backup));
        data[data.length / 2] ^= 1;
        Files.write(archive(backup), data);
        Files.writeString(files(server).resolve("world.dat"), "current");
        cluster.core.backups().restore(backup.id(), new RestoreBackupRequest(null, null));
        assertThat(finished(backup).error()).contains("damaged");
        assertThat(files(server).resolve("world.dat")).hasContent("current");
        assertThat(cluster.core.backups().list(server)).as("no copy of the current files, because nothing was replaced").hasSize(1);
    }

    @Test
    void aServerThatIsNoLongerPersistentDoesNotLoseFilesToARunningBackup() throws Exception {
        stopServer(server);
        var world = new byte[120_000_000];
        new Random(1).nextBytes(world);
        Files.write(files(server).resolve("region.mca"), world);
        var group = cluster.core.groups().get(InstanceKind.SERVER, "Survival");
        var changed = Json.write(group).replace("\"persistent\":true", "\"persistent\":false");
        cluster.core.groups().update(InstanceKind.SERVER, "Survival", Json.read(changed, GroupSpec.class), true);

        var backup = cluster.core.backups().create(current(server), null);
        cluster.core.instances().start(current(server));
        cluster.await(() -> current(server).state() == InstanceState.RUNNING);

        assertThat(files(server).resolve("region.mca")).doesNotExist();
        assertThat(cluster.nodeDirectory("eu").resolve("discarded/Survival-1-" + server.id() + "/region.mca")).hasBinaryContent(world);
        // Whoever was first: the backup is complete, or it says why there is none.
        var result = finished(backup);
        if (result.state() == BackupView.State.READY) {
            assertThat(result.dataBytes()).isGreaterThan(world.length);
        } else {
            assertThat(result.error()).contains("no longer persistent");
        }
    }
}
