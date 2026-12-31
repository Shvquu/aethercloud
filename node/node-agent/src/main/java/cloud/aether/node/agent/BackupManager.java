package cloud.aether.node.agent;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.common.util.SafePaths;
import cloud.aether.node.deployment.BackupArchive;
import cloud.aether.node.process.ServerProcess;
import cloud.aether.protocol.message.NodeMessages.BackupFile;
import cloud.aether.protocol.message.NodeMessages.BackupFinished;
import cloud.aether.protocol.message.NodeMessages.BackupListing;
import cloud.aether.protocol.message.NodeMessages.BackupRestored;
import cloud.aether.protocol.message.NodeMessages.CreateBackup;
import cloud.aether.protocol.message.NodeMessages.DeleteBackup;
import cloud.aether.protocol.message.NodeMessages.RestoreBackup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Copies of the files of persistent instances. One backup or restore runs at a time, so that the disk is left to the servers.
 *
 * <p>An archive lies in {@code <backups>/<instance>/<id>.zip} with its description next to it in {@code <id>.json}. A restore unpacks
 * into {@code <data>/restoring/<instance>/new} and then exchanges the directories; {@link #recover} finishes or undoes an exchange
 * that was interrupted.
 */
final class BackupManager implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(BackupManager.class);
    private static final Pattern BACKUP_ID = Pattern.compile("bkp_[A-Za-z0-9]{1,40}");
    private static final Duration ANSWER_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration SAVE_TIMEOUT = Duration.ofMinutes(3);
    private static final int MAX_NAMED_FILES = 5;
    private static final long MEGABYTE = 1024L * 1024;

    private final NodeConfig config;
    private final String node;
    private final InstanceManager instances;
    private final Consumer<Object> output;
    private final Path restoring;
    /** Marks servers whose automatic saving is switched off, for an agent that dies in the meantime. */
    private final Path paused;
    private final ExecutorService queue = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("aether-backup").factory());
    private final ExecutorService resumers = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-backup-resume-", 0).factory());
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private volatile boolean closing;

    private static final class Job {
        final String instanceId;
        volatile String cancelled;
        volatile Thread thread;
        /** Whether the result of the backup of the current files was reported. */
        boolean currentReported;

        Job(String instanceId) {
            this.instanceId = instanceId;
        }

        void cancel(String reason) {
            cancelled = reason;
            var worker = thread;
            if (worker != null) {
                worker.interrupt();
            }
        }

        void check() {
            if (cancelled != null) {
                throw AetherException.conflict(cancelled);
            }
        }
    }

    /** What {@link #recover} needs to know about a restore. */
    record Restore(String backupId, String instanceId, List<String> exclude) {
    }

    /** @param output gets the results, which must not be lost */
    BackupManager(NodeConfig config, String node, InstanceManager instances, Consumer<Object> output) {
        this.config = config;
        this.node = node;
        this.instances = instances;
        this.output = output;
        this.restoring = config.data().resolve("restoring");
        this.paused = config.data().resolve("saving-paused");
        instances.beforeRemoval(id -> cancel(id, "The server was deleted or is no longer persistent"));
    }

    private Path archive(String instanceId, String backupId) {
        InstanceManager.requireId(instanceId);
        if (backupId == null || !BACKUP_ID.matcher(backupId).matches()) {
            throw AetherException.invalid("Invalid backup id");
        }
        return config.backups().resolve(instanceId).resolve(backupId + ".zip");
    }

    private Path description(String instanceId, String backupId) {
        return archive(instanceId, backupId).resolveSibling(backupId + ".json");
    }

    // ---- requests ------------------------------------------------------------------------------------------------

    void create(CreateBackup request) {
        var file = description(request.instanceId(), request.backupId());
        if (Files.exists(file)) {
            return; // A repeated request.
        }
        requireDirectory();
        submit(request.backupId(), null, request.instanceId(), job -> {
            BackupFinished result;
            try {
                result = new BackupFinished(request.backupId(), make(job, request), null);
            } catch (IOException | RuntimeException e) {
                result = new BackupFinished(request.backupId(), null, describe(job, e));
                LOG.warn("Backup of {} failed: {}", request.name(), result.error());
            }
            output.accept(result);
        });
    }

    void restore(RestoreBackup request) {
        requireDirectory();
        InstanceManager.requireId(request.instanceId());
        read(request.sourceInstanceId(), request.backupId());
        submit(request.backupId(), request.before() == null ? null : request.before().backupId(), request.instanceId(), job -> {
            String error = null;
            try {
                replace(job, request);
            } catch (IOException | RuntimeException e) {
                error = describe(job, e);
                LOG.warn("Restoring backup {} to {} failed: {}", request.backupId(), request.instanceId(), error);
                if (request.before() != null && !job.currentReported) {
                    // Nothing was replaced, so no copy was needed.
                    output.accept(new BackupFinished(request.before().backupId(), null, null));
                }
            }
            output.accept(new BackupRestored(request.backupId(), request.instanceId(), error));
        });
    }

    void delete(DeleteBackup request) {
        var archive = archive(request.instanceId(), request.backupId());
        requireDirectory();
        if (jobs.containsKey(request.backupId())) {
            throw AetherException.conflict("The backup is being used; try again when that is done");
        }
        try {
            // The description goes last: without it, nothing would tell of a remaining archive.
            Files.deleteIfExists(archive);
            Files.deleteIfExists(description(request.instanceId(), request.backupId()));
            deleteIfEmpty(archive.getParent());
        } catch (IOException e) {
            throw new AetherException(ErrorCode.INTERNAL, "Cannot delete the backup: " + e, e);
        }
    }

    BackupListing list() {
        requireDirectory();
        // Read before the files, so that a backup which ends meanwhile is in one of the lists.
        var active = List.copyOf(jobs.keySet());
        var files = new ArrayList<BackupFile>();
        if (Files.isDirectory(config.backups())) {
            try (var found = Files.find(config.backups(), 2, (path, attributes) -> attributes.isRegularFile() && path.toString().endsWith(".json"))) {
                for (var file : found.toList()) {
                    var described = read(file);
                    // Several nodes may share the directory.
                    if (described != null && (config.backupsDirectory() == null || node.equals(described.node())) && Files.exists(archive(described.instanceId(), described.id()))) {
                        files.add(described);
                    }
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                throw new AetherException(ErrorCode.INTERNAL, "Cannot read the backups directory: " + e.getMessage(), e);
            }
        }
        return new BackupListing(files, active);
    }

    /** A missing directory of a mounted disk must not look like one without backups. */
    private void requireDirectory() {
        if (config.backupsDirectory() != null && !Files.isDirectory(config.backups())) {
            throw AetherException.conflict("The backups directory " + config.backups() + " does not exist; is its disk mounted?");
        }
    }

    /** @param second id of another backup that is made on the way, or null */
    private void submit(String backupId, String second, String instanceId, Consumer<Job> work) {
        var job = new Job(instanceId);
        if (closing) {
            throw new AetherException(ErrorCode.NODE_UNAVAILABLE, "The node is shutting down");
        }
        if (jobs.putIfAbsent(backupId, job) != null) {
            return; // A repeated request.
        }
        if (second != null) {
            jobs.put(second, job);
        }
        queue.execute(() -> {
            job.thread = Thread.currentThread();
            try {
                work.accept(job);
            } finally {
                job.thread = null;
                Thread.interrupted();
                jobs.values().removeIf(j -> j == job);
            }
        });
    }

    private void cancel(String instanceId, String reason) {
        jobs.values().stream().filter(j -> j.instanceId.equals(instanceId)).forEach(j -> j.cancel(reason));
    }

    private static String describe(Job job, Exception e) {
        Thread.interrupted();
        if (job.cancelled != null) {
            return job.cancelled;
        }
        if (!(e instanceof AetherException)) {
            LOG.warn("Backup work failed", e);
        }
        return e instanceof IOException ? "Cannot read or write files: " + e : AetherException.describe(e);
    }

    // ---- backup --------------------------------------------------------------------------------------------------

    /** Returns null if there is nothing to back up. */
    private BackupFile make(Job job, CreateBackup request) throws IOException {
        var lock = instances.files(request.instanceId());
        lock.lock();
        try {
            return copy(job, request);
        } finally {
            lock.unlock();
        }
    }

    private BackupFile copy(Job job, CreateBackup request) throws IOException {
        job.check();
        var id = request.instanceId();
        var process = instances.processForBackup(id);
        var directory = instances.directory(id);
        if (!Files.isDirectory(directory)) {
            if (process != null) {
                throw new NoSuchFileException(directory.toString());
            }
            return null;
        }
        var started = Instant.now();
        var warnings = new ArrayList<String>();
        BackupArchive.Check check = () -> {
            job.check();
            if (!instances.isUnchanged(id, process)) {
                throw AetherException.conflict(request.name() + " was started or stopped during the backup");
            }
        };
        boolean pause = process != null && instances.hasWorlds(id);
        if (process != null && !pause && !instances.isProxy(id)) {
            warnings.add("The server was running, and AETHER does not know how its software pauses saving. Stop the server before a backup to be sure.");
        }
        BackupArchive.Result written;
        try {
            if (pause) {
                pause(id, warnings);
            }
            check.run();
            BackupArchive.createPrivateDirectory(config.backups());
            written = new BackupArchive(archive(id, request.backupId())).write(directory, request.exclude(), config.backupMinFreeMb() * MEGABYTE, check);
        } finally {
            if (pause) {
                Thread.interrupted(); // The server must save again, whatever ended the backup.
                resume(id);
            }
        }
        if (!written.changed().isEmpty()) {
            warnings.add(count(written.changed(), "changed while it was copied", "changed while they were copied"));
        }
        if (!written.links().isEmpty()) {
            warnings.add(count(written.links(), "is a symbolic link and was left out", "are symbolic links and were left out"));
        }
        var result = new BackupFile(request.backupId(), id, request.name(), request.kind(), request.group(), request.version(), node, request.reason(),
            request.note(), request.exclude(), started, Instant.now(), written.size(), written.data(), written.files(), written.sha256(), warnings);
        SecretBox.writePrivate(description(id, request.backupId()), Json.write(result));
        LOG.info("Backed up {}: {} files, {} MB", request.name(), written.files(), written.size() / MEGABYTE);
        return result;
    }

    private static String count(List<String> files, String one, String many) {
        var names = String.join(", ", files.subList(0, Math.min(files.size(), MAX_NAMED_FILES))) + (files.size() > MAX_NAMED_FILES ? ", …" : "");
        return (files.size() == 1 ? "1 file " + one : files.size() + " files " + many) + ": " + names;
    }

    private Path marker(String instanceId) {
        return paused.resolve(instanceId);
    }

    /** Makes the server write its worlds and then leave them alone. */
    private void pause(String id, List<String> warnings) throws IOException {
        Files.createDirectories(paused);
        boolean left = Files.exists(marker(id));
        if (!left) {
            Files.createFile(marker(id));
        }
        var disabled = instances.ask(id, "save-off", ANSWER_TIMEOUT, List.of("Automatic saving is now disabled", "Saving is already turned off"));
        if ("Saving is already turned off".equals(disabled) && !left) {
            // Somebody else did that, and may still need it.
            Files.delete(marker(id));
        }
        if (instances.ask(id, "save-all flush", SAVE_TIMEOUT, List.of("Saved the game")) == null) {
            warnings.add("The server did not confirm that it saved its worlds, so the latest changes may be missing");
        }
    }

    private void resume(String id) {
        if (!Files.exists(marker(id))) {
            return;
        }
        if (tryResume(id)) {
            return;
        }
        // After a restart of the agent, commands need the plugin, which connects again on its own.
        resumers.execute(() -> {
            try {
                for (int attempt = 0; attempt < 120 && !tryResume(id); attempt++) {
                    Thread.sleep(5000);
                }
                if (Files.exists(marker(id))) {
                    LOG.error("{} does not save its worlds automatically since a backup; run 'save-on' in its console", id);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); // The next agent sees the marker.
            }
        });
    }

    /** Returns whether nothing is left to do. */
    private boolean tryResume(String id) {
        try {
            if (instances.isRunning(id)) {
                instances.command(id, "save-on");
            }
            Files.deleteIfExists(marker(id));
            return true;
        } catch (IOException | RuntimeException e) {
            LOG.debug("Cannot switch on saving of {} yet: {}", id, AetherException.describe(e));
            return false;
        }
    }

    // ---- restore -------------------------------------------------------------------------------------------------

    private void replace(Job job, RestoreBackup request) throws IOException {
        var backup = read(request.sourceInstanceId(), request.backupId());
        var archive = new BackupArchive(archive(request.sourceInstanceId(), request.backupId()));
        var id = request.instanceId();
        var lock = instances.files(id);
        lock.lock();
        try {
            job.check();
            requireStopped(id);
            archive.verify(backup.sha256(), job::check);
            if (request.before() != null) {
                keepCurrent(job, request.before());
            }
            var work = restoring.resolve(id);
            SafePaths.deleteTree(work);
            Files.createDirectories(work);
            try {
                BackupArchive.requireSpace(work, backup.data() + config.backupMinFreeMb() * MEGABYTE, "the restored files");
                Files.writeString(work.resolve("restore.json"), Json.write(new Restore(backup.id(), id, backup.exclude())));
                archive.extract(work.resolve("unpacking"), job::check);
                requireStopped(id);
                job.check();
            } catch (IOException | RuntimeException e) {
                Thread.interrupted();
                SafePaths.deleteTree(work);
                throw e;
            }
            Files.move(work.resolve("unpacking"), work.resolve("new"), StandardCopyOption.ATOMIC_MOVE);
            exchange(work, new Restore(backup.id(), id, backup.exclude()));
            LOG.info("Restored backup {} to {}", backup.id(), id);
        } finally {
            lock.unlock();
        }
    }

    private void requireStopped(String id) {
        if (instances.isActive(id)) {
            throw AetherException.conflict("The server has to be stopped before a backup is restored");
        }
    }

    private void keepCurrent(Job job, CreateBackup before) {
        BackupFile saved;
        job.currentReported = true;
        try {
            saved = copy(job, before);
        } catch (IOException | RuntimeException e) {
            var error = describe(job, e);
            output.accept(new BackupFinished(before.backupId(), null, error));
            throw AetherException.conflict("The current files could not be backed up first: " + error);
        }
        output.accept(new BackupFinished(before.backupId(), saved, null));
    }

    /** Puts {@code new} in place of the instance directory. Each step can be repeated by {@link #recover}. */
    private void exchange(Path work, Restore restore) throws IOException {
        var directory = instances.directory(restore.instanceId());
        var old = work.resolve("old");
        var fresh = work.resolve("new");
        if (Files.exists(fresh)) {
            if (Files.exists(directory)) {
                Files.move(directory, old, StandardCopyOption.ATOMIC_MOVE);
            }
            try {
                Files.createDirectories(directory.getParent());
                Files.move(fresh, directory, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                if (Files.exists(old)) {
                    Files.move(old, directory, StandardCopyOption.ATOMIC_MOVE);
                }
                SafePaths.deleteTree(work);
                throw e;
            }
        }
        // The backup is in place now. Trouble with what is left of the old files does not change that.
        try {
            if (Files.exists(old)) {
                BackupArchive.carryOver(old, directory, restore.exclude());
            }
            SafePaths.deleteTree(work);
        } catch (IOException e) {
            LOG.warn("Cannot clean up {} after a restore: {}", work, e.toString());
        }
    }

    // ---- after a restart of the agent ----------------------------------------------------------------------------

    /** Completes what the last agent left behind. Runs before any instance can be started. */
    void recover() {
        try {
            for (var work : entries(restoring)) {
                recover(work);
            }
            for (var marker : entries(paused)) {
                resume(marker.getFileName().toString());
            }
            for (var directory : entries(config.backups())) {
                if (Files.isDirectory(directory)) {
                    removeRemains(directory);
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.error("Cannot clean up after interrupted backups", e);
        }
    }

    private void recover(Path work) throws IOException {
        var file = work.resolve("restore.json");
        if (!Files.exists(file)) {
            SafePaths.deleteTree(work);
            return;
        }
        var restore = Json.read(Files.readString(file), Restore.class);
        // Without "new", the exchange has either not begun or the restored files are in place already.
        boolean complete = Files.exists(work.resolve("new")) || Files.exists(work.resolve("old"));
        if (complete) {
            LOG.info("Finishing the interrupted restore of {}", restore.instanceId());
            exchange(work, restore);
        } else {
            SafePaths.deleteTree(work);
        }
        output.accept(new BackupRestored(restore.backupId(), restore.instanceId(), complete ? null : "The node was restarted before the backup was unpacked"));
    }

    /** Archives without a description are incomplete. Those of other nodes in a shared directory are left alone while they may be in use. */
    private void removeRemains(Path directory) throws IOException {
        var limit = Instant.now().minus(Duration.ofDays(1));
        for (var file : entries(directory)) {
            var name = file.getFileName().toString();
            boolean remains = name.endsWith(".part") || name.endsWith(".zip") && !Files.exists(directory.resolve(name.replace(".zip", ".json")));
            if (remains && (config.backupsDirectory() == null || Files.getLastModifiedTime(file).toInstant().isBefore(limit))) {
                LOG.info("Removing the incomplete backup {}", file);
                Files.deleteIfExists(file);
            }
        }
        deleteIfEmpty(directory);
    }

    private static List<Path> entries(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var files = Files.list(directory)) {
            return files.toList();
        }
    }

    private static void deleteIfEmpty(Path directory) throws IOException {
        if (Files.isDirectory(directory) && entries(directory).isEmpty()) {
            Files.deleteIfExists(directory);
        }
    }

    private BackupFile read(String instanceId, String backupId) {
        var described = read(description(instanceId, backupId));
        if (described == null || !Files.exists(archive(instanceId, backupId))) {
            throw AetherException.notFound("Files of backup", backupId);
        }
        return described;
    }

    private static BackupFile read(Path file) {
        try {
            return Json.read(Files.readString(file), BackupFile.class);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException | JacksonException e) {
            LOG.warn("Ignored the unreadable backup description {}: {}", file, e.toString());
            return null;
        }
    }

    /** Ends running work, so that no server is left with saving switched off. */
    @Override
    public void close() {
        closing = true;
        jobs.values().forEach(j -> j.cancel("The node agent was stopped"));
        queue.shutdown();
        resumers.shutdownNow();
        try {
            if (!queue.awaitTermination(20, TimeUnit.SECONDS)) {
                LOG.warn("A backup did not end in time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
