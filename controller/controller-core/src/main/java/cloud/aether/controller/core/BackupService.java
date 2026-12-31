package cloud.aether.controller.core;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.BackupSpec;
import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.BackupView.Reason;
import cloud.aether.api.model.BackupView.State;
import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RestoreBackupRequest;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.minecraft.MinecraftVersion;
import cloud.aether.common.util.Ids;
import cloud.aether.controller.database.Backup;
import cloud.aether.controller.database.BackupRepository;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.Instance.Desired;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Backups of persistent instances: made on request and by the schedule of the group. The nodes do the work and keep the files; they
 * report the result in an event, and after each connect they are asked what they have.
 */
public final class BackupService {
    private static final Logger LOG = LoggerFactory.getLogger(BackupService.class);
    static final String ALERT = "backup-failed";
    private static final Duration RETRY = Duration.ofHours(1);
    private static final Duration LISTING_TIMEOUT = Duration.ofMinutes(1);
    private static final int MAX_NOTE = 200;
    /** A Monday, so that weekly backups are made on Mondays. */
    private static final LocalDateTime FIRST_DAY = LocalDateTime.of(2024, 1, 1, 0, 0);

    private final BackupRepository backups;
    private final InstanceRepository instances;
    private final GroupRepository groups;
    private final RootRepository roots;
    private final InstanceService service;
    private final MonitoringService monitoring;
    private final NodeGateway nodes;
    private final EventBus events;
    private final ExecutorService workers;
    private final Clock clock;
    private final ZoneId zone;
    /** Held while the state of a backup is read and changed. Never while a node is asked. */
    private final ReentrantLock lock = new ReentrantLock();

    /** @param zone in which the groups give the time of their backups */
    public BackupService(BackupRepository backups, InstanceRepository instances, GroupRepository groups, RootRepository roots, InstanceService service,
                         MonitoringService monitoring, NodeGateway nodes, EventBus events, ExecutorService workers, Clock clock, ZoneId zone) {
        this.backups = backups;
        this.instances = instances;
        this.groups = groups;
        this.roots = roots;
        this.service = service;
        this.monitoring = monitoring;
        this.nodes = nodes;
        this.events = events;
        this.workers = workers;
        this.clock = clock;
        this.zone = zone;
    }

    // ---- operations ----------------------------------------------------------------------------------------------

    /** Newest first, also those of deleted instances. */
    public List<BackupView> list() {
        return backups.findAll().stream().map(Backup::view).toList();
    }

    public List<BackupView> list(Instance instance) {
        return backups.findByInstance(instance.id()).stream().map(Backup::view).toList();
    }

    public BackupView get(String id) {
        return require(id).view();
    }

    private Backup require(String id) {
        return backups.find(id).orElseThrow(() -> AetherException.notFound("Backup", id));
    }

    /** Returns once the node has accepted the work. */
    public BackupView create(Instance instance, String note) {
        if (note != null && note.length() > MAX_NOTE) {
            throw AetherException.invalid("note must have at most " + MAX_NOTE + " characters");
        }
        requirePossible(instance);
        var backup = insert(instance, Reason.MANUAL, note == null || note.isBlank() ? null : note.strip());
        try {
            ask(requireRoot(backup), message(backup, instance));
        } catch (RuntimeException e) {
            backups.delete(backup.id());
            throw e;
        }
        return backup.view();
    }

    private static void requirePossible(Instance instance) {
        if (!instance.persistent()) {
            throw AetherException.conflict(instance.name() + " is not persistent: its files are reset at each start, so there is nothing to back up");
        }
        if (instance.rootId() == null) {
            throw AetherException.conflict(instance.name() + " has never been started, so it has no files yet");
        }
        if (instance.desired() == Desired.DELETED) {
            throw AetherException.conflict(instance.name() + " is being deleted");
        }
        if (instance.state() == InstanceState.PREPARING || instance.state() == InstanceState.STARTING || instance.state() == InstanceState.STOPPING) {
            throw AetherException.conflict(instance.name() + " is " + instance.state().name().toLowerCase(java.util.Locale.ROOT)
                + "; try again when it runs or has stopped");
        }
    }

    private Backup insert(Instance instance, Reason reason, String note) {
        var root = roots.find(instance.rootId()).orElseThrow(() -> AetherException.notFound("Root", instance.rootId()));
        var now = now();
        var backup = new Backup(new BackupView(Ids.next("bkp"), State.RUNNING, reason, note, instance.id(), instance.name(), instance.kind(), instance.group(),
            instance.version(), root.id(), root.name(), 0, 0, 0, List.of(), null, now, null, null, null), now);
        lock.lock();
        try {
            requireIdle(instance);
            backups.save(backup);
        } finally {
            lock.unlock();
        }
        changed(backup);
        return backup;
    }

    private void requireIdle(Instance instance) {
        for (var other : backups.findAll()) {
            if (other.isBusy() && (other.view().instanceId().equals(instance.id()) && other.view().state() == State.RUNNING
                || instance.id().equals(other.view().restoringTo()))) {
                throw AetherException.conflict("A backup of " + instance.name() + " is being " + (other.view().state() == State.RUNNING ? "made" : "restored"));
            }
        }
    }

    private NodeMessages.CreateBackup message(Backup backup, Instance instance) {
        var view = backup.view();
        var exclude = groups.find(instance.group()).map(GroupSpec::backup).orElseGet(BackupSpec::defaults).exclude();
        return new NodeMessages.CreateBackup(view.id(), view.instanceId(), view.instanceName(), view.kind(), view.group(), view.version(), view.reason(),
            view.note(), exclude);
    }

    /** Replaces the files of a stopped instance. Returns once the node has accepted the work. */
    public BackupView restore(String id, RestoreBackupRequest request) {
        var backup = require(id);
        var view = backup.view();
        var key = request.target() == null ? view.instanceId() : request.target();
        var target = instances.find(key).orElseThrow(() -> request.target() != null ? AetherException.notFound("Instance", key)
            : AetherException.conflict(view.instanceName() + " was deleted. Create a persistent server and name it as the target"));
        requireRestorable(view, target);
        if (target.rootId() == null) {
            // It has not been started yet, so it may as well run where the files are.
            var root = roots.find(view.rootId()).orElseThrow(() -> AetherException.notFound("Root", view.rootName()));
            target = service.mutate(target.id(), i -> i.rootId() == null && i.desired() == Desired.STOPPED ? i.withPlacement(root.id(), i.port(), i.version()) : i)
                .orElseThrow(() -> AetherException.notFound("Instance", key));
        }
        var instance = target;
        var root = roots.find(instance.rootId()).orElseThrow(() -> AetherException.notFound("Root", instance.rootId()));
        Backup before = null;
        lock.lock();
        try {
            backup = require(id);
            if (backup.view().state() != State.READY) {
                throw AetherException.conflict("The backup is " + backup.view().state().name().toLowerCase(java.util.Locale.ROOT) + " and cannot be restored");
            }
            requireIdle(instance);
            if (request.keepCurrent()) {
                before = insert(instance, Reason.BEFORE_RESTORE, null);
            }
            backup = backup.restoringTo(instance.id(), now());
            backups.save(backup);
        } finally {
            lock.unlock();
        }
        changed(backup);
        try {
            ask(root, new NodeMessages.RestoreBackup(id, view.instanceId(), instance.id(), before == null ? null : message(before, instance)));
        } catch (RuntimeException e) {
            if (before != null) {
                remove(before);
            }
            update(id, b -> b.notRestored(now()));
            if (e instanceof AetherException failure && failure.code() == ErrorCode.NOT_FOUND && !root.id().equals(view.rootId())) {
                throw AetherException.conflict("The backup lies on root " + view.rootName() + ", but " + instance.name() + " belongs to root " + root.name()
                    + ". Restore it to a server on " + view.rootName() + ", or let both nodes use the same backups directory");
            }
            throw e;
        }
        return backup.view();
    }

    private void requireRestorable(BackupView backup, Instance target) {
        var group = groups.find(target.group());
        // An instance stays persistent until its next start when its group no longer is.
        if (!target.persistent() || group.isPresent() && !group.get().persistent()) {
            throw AetherException.conflict(target.name() + " is not persistent, so its files would be reset at the next start");
        }
        if (target.kind() != backup.kind()) {
            throw AetherException.conflict("The backup is of a " + backup.kind().name().toLowerCase(java.util.Locale.ROOT) + ", and " + target.name() + " is not one");
        }
        if (target.state().isActive() || target.desired() != Desired.STOPPED) {
            throw AetherException.conflict("Stop " + target.name() + " first: its files can only be replaced while it does not run");
        }
        if (group.isPresent() && !group.get().type().isProxy() && isNewer(backup.version(), group.get().minecraftVersion())) {
            throw AetherException.conflict("The backup is from Minecraft " + backup.version() + ", and the group " + target.group() + " runs "
                + group.get().minecraftVersion() + ". Minecraft cannot open worlds of a newer version");
        }
    }

    private static boolean isNewer(String version, String than) {
        try {
            return version != null && than != null && MinecraftVersion.parse(version).compareTo(MinecraftVersion.parse(than)) > 0;
        } catch (RuntimeException e) {
            return false; // CUSTOM software has versions of its own.
        }
    }

    /** Deletes the files and the entry. Of a root that no longer exists, only the entry is left. */
    public void delete(String id) {
        var backup = require(id);
        if (backup.isBusy()) {
            throw AetherException.conflict("The backup is being " + (backup.view().state() == State.RUNNING ? "made" : "restored") + "; try again when that is done");
        }
        var root = roots.find(backup.view().rootId());
        if (root.isPresent()) {
            try {
                ask(root.get(), new NodeMessages.DeleteBackup(id, backup.view().instanceId()));
            } catch (AetherException e) {
                if (backup.view().state() != State.FAILED || e.code() != ErrorCode.NODE_UNAVAILABLE) {
                    throw e;
                }
            }
        }
        remove(backup);
    }

    private void remove(Backup backup) {
        if (backups.delete(backup.id())) {
            events.publish(EventTypes.BACKUP_DELETED, Permissions.INSTANCES_BACKUPS, Map.of("id", backup.id(), "instanceId", backup.view().instanceId()));
        }
    }

    private Root requireRoot(Backup backup) {
        return roots.find(backup.view().rootId()).orElseThrow(() -> AetherException.notFound("Root", backup.view().rootName()));
    }

    private void ask(Root root, Object message) {
        ask(root, message, Void.class, Duration.ofSeconds(15));
    }

    private <T> T ask(Root root, Object message, Class<T> type, Duration timeout) {
        try {
            return nodes.request(root.node().id(), message, type, timeout).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof AetherException failure) {
                if (failure.code() == ErrorCode.UNSUPPORTED) {
                    throw new AetherException(ErrorCode.UNSUPPORTED, "The node on " + root.name() + " is too old for backups; upgrade it to the version of the controller");
                }
                throw failure;
            }
            throw e;
        }
    }

    private void changed(Backup backup) {
        events.publish(EventTypes.BACKUP_CHANGED, Permissions.INSTANCES_BACKUPS, backup.view());
    }

    /** PostgreSQL keeps microseconds. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private Optional<Backup> update(String id, java.util.function.UnaryOperator<Backup> change) {
        Backup after;
        lock.lock();
        try {
            var before = backups.find(id);
            if (before.isEmpty()) {
                return before;
            }
            after = change.apply(before.get());
            if (after == before.get()) {
                return before;
            }
            backups.save(after);
        } finally {
            lock.unlock();
        }
        changed(after);
        return Optional.of(after);
    }

    // ---- what nodes report ---------------------------------------------------------------------------------------

    void onFinished(Root root, NodeMessages.BackupFinished event) {
        var known = backups.find(event.backupId());
        if (known.isPresent() && !isFrom(root, known.get())) {
            LOG.warn("Ignored the report of {} about backup {} of another root", root.name(), event.backupId());
            return;
        }
        if (event.file() != null) {
            store(root, event.file());
            if (known.isEmpty() || known.get().view().state() != State.READY) {
                LOG.info("Backed up {} on {}", event.file().name(), root.name());
            }
            monitoring.resolve(ALERT, event.file().instanceId());
        } else if (event.error() == null) {
            known.ifPresent(this::remove);
        } else {
            update(event.backupId(), b -> b.withFailure(event.error(), now())).ifPresent(this::failed);
        }
    }

    private void failed(Backup backup) {
        var view = backup.view();
        LOG.warn("The backup of {} failed: {}", view.instanceName(), view.error());
        if (view.reason() == Reason.SCHEDULED) {
            monitoring.open(ALERT, AlertView.Severity.WARNING, "instance", view.instanceId(), view.instanceName(), "The scheduled backup failed: " + view.error());
        }
    }

    /** A root may only speak about its own backups, or about those of a root that no longer exists: its machine may have been registered again. */
    private boolean isFrom(Root root, Backup backup) {
        return backup.view().rootId().equals(root.id()) || roots.find(backup.view().rootId()).isEmpty();
    }

    private void store(Root root, NodeMessages.BackupFile file) {
        Backup stored;
        lock.lock();
        try {
            var known = backups.find(file.id());
            if (known.isPresent() && known.get().view().state() == State.RESTORING) {
                return;
            }
            var error = known.filter(b -> b.view().state() == State.READY).map(b -> b.view().error()).orElse(null);
            stored = new Backup(new BackupView(file.id(), State.READY, file.reason(), file.note(), file.instanceId(), file.name(), file.kind(), file.group(),
                file.version(), root.id(), root.name(), file.size(), file.data(), file.files(), file.warnings(), error,
                known.map(b -> b.view().createdAt()).orElse(file.createdAt()), file.finishedAt(), null, known.map(b -> b.view().restoredAt()).orElse(null)), now());
            if (known.isPresent() && known.get().view().equals(stored.view())) {
                return;
            }
            backups.save(stored);
        } finally {
            lock.unlock();
        }
        changed(stored);
    }

    void onRestored(Root root, NodeMessages.BackupRestored event) {
        var target = instances.find(event.instanceId());
        if (target.isEmpty() || !root.id().equals(target.get().rootId())) {
            LOG.warn("Ignored the report of {} about a restore to {}", root.name(), event.instanceId());
            return;
        }
        update(event.backupId(), b -> {
            if (event.error() == null) {
                LOG.info("Restored the backup of {} from {} to {}", b.view().instanceName(), b.view().createdAt(), target.get().name());
            } else {
                LOG.warn("Restoring a backup to {} failed: {}", target.get().name(), event.error());
            }
            return b.restored(event.error() == null ? null : "Restoring it to " + target.get().name() + " failed: " + event.error(), now());
        });
    }

    /** Compares the entries with the files of a node that has connected. */
    void synchronizeSoon(Root root) {
        workers.execute(() -> {
            try {
                synchronize(root);
            } catch (RuntimeException e) {
                LOG.warn("Cannot compare the backups of {}: {}", root.name(), AetherException.describe(e));
            }
        });
    }

    private void synchronize(Root root) {
        var asked = now();
        NodeMessages.BackupListing listing;
        try {
            listing = ask(root, new NodeMessages.ListBackups(), NodeMessages.BackupListing.class, LISTING_TIMEOUT);
        } catch (AetherException e) {
            if (e.code() == ErrorCode.UNSUPPORTED) {
                return;
            }
            throw e;
        }
        if (listing == null) {
            return;
        }
        var files = listing.files().stream().collect(Collectors.toMap(NodeMessages.BackupFile::id, f -> f, (a, b) -> a));
        var onNode = instances.findByRoot(root.id()).stream().map(Instance::id).collect(Collectors.toSet());
        for (var backup : backups.findAll()) {
            var view = backup.view();
            if (!backup.changedAt().isBefore(asked) || listing.active().contains(view.id())) {
                continue; // An event has told more, or will.
            }
            if (view.state() == State.RESTORING && onNode.contains(view.restoringTo())) {
                update(view.id(), b -> b.view().state() != State.RESTORING ? b
                    : b.restored("The node was restarted during the restore, and its result is unknown. Check the files of the server", now()));
            } else if (view.rootId().equals(root.id()) && !files.containsKey(view.id())) {
                if (view.state() == State.RUNNING) {
                    update(view.id(), b -> b.view().state() != State.RUNNING ? b : b.withFailure("The node was restarted during the backup", now()))
                        .filter(b -> b.view().state() == State.FAILED).ifPresent(this::failed);
                } else if (view.state() == State.READY) {
                    update(view.id(), b -> b.view().state() != State.READY ? b : b.withFailure("The archive is missing on the node", now()));
                }
            }
        }
        for (var file : files.values()) {
            if (backups.find(file.id()).map(b -> isFrom(root, b)).orElse(true)) {
                store(root, file);
            }
        }
    }

    // ---- schedule ------------------------------------------------------------------------------------------------

    /** Starts the backups that are due and deletes those that are no longer needed. */
    void run() {
        var all = backups.findAll();
        for (var backup : all) {
            if (backup.isBusy() && roots.find(backup.view().rootId()).isEmpty()) {
                update(backup.id(), b -> b.withFailure("The root was removed", now()));
            }
        }
        var byInstance = all.stream().collect(Collectors.groupingBy(b -> b.view().instanceId()));
        var specs = new HashMap<String, GroupSpec>();
        groups.findAll().forEach(g -> specs.put(g.name(), g));
        var scheduled = new java.util.HashSet<String>();
        for (var instance : instances.findAll()) {
            var group = specs.get(instance.group());
            if (group == null || !instance.persistent() || instance.desired() == Desired.DELETED) {
                continue;
            }
            var own = byInstance.getOrDefault(instance.id(), List.of());
            try {
                if (group.backup().intervalHours() > 0) {
                    scheduled.add(instance.id());
                    if (isDue(instance, group.backup(), own)) {
                        start(instance, own);
                    }
                }
                prune(instance, group.backup(), own);
            } catch (RuntimeException e) {
                LOG.warn("The backups of {} could not be managed: {}", instance.name(), AetherException.describe(e));
            }
        }
        monitoring.openAlerts().stream().filter(a -> a.rule().equals(ALERT) && !scheduled.contains(a.subjectId()))
            .forEach(a -> monitoring.resolve(ALERT, a.subjectId()));
    }

    private boolean isDue(Instance instance, BackupSpec spec, List<Backup> own) {
        var slot = lastSlot(clock.instant(), zone, spec);
        if (instance.rootId() == null || instance.createdAt().isAfter(slot) || own.stream().anyMatch(Backup::isBusy)
            || instance.state() != InstanceState.RUNNING && instance.state() != InstanceState.STOPPED && instance.state() != InstanceState.CRASHED
            || roots.find(instance.rootId()).filter(r -> nodes.isConnected(r.node().id())).isEmpty()) {
            return false;
        }
        var last = own.stream().map(Backup::view).filter(b -> b.reason() == Reason.SCHEDULED).findFirst().orElse(null);
        if (last != null && last.state() == State.FAILED && last.finishedAt() != null && last.finishedAt().plus(RETRY).isAfter(clock.instant())) {
            return false;
        }
        if (last != null && last.state() != State.FAILED && !last.createdAt().isBefore(slot)) {
            return false;
        }
        // Copies of files that have not changed would only push older states out.
        return instance.state() == InstanceState.RUNNING || own.stream().map(Backup::view).filter(b -> b.state() == State.READY).findFirst()
            .map(b -> instance.stoppedAt() == null || instance.stoppedAt().isAfter(b.createdAt())).orElse(true);
    }

    private void start(Instance instance, List<Backup> own) {
        // The next attempt takes the place of the failed ones.
        own.stream().filter(b -> b.view().state() == State.FAILED && b.view().reason() == Reason.SCHEDULED).forEach(this::remove);
        var backup = insert(instance, Reason.SCHEDULED, null);
        try {
            ask(requireRoot(backup), message(backup, instance));
        } catch (RuntimeException e) {
            update(backup.id(), b -> b.withFailure(AetherException.describe(e), now())).ifPresent(this::failed);
        }
    }

    private void prune(Instance instance, BackupSpec spec, List<Backup> own) {
        var root = instance.rootId() == null ? null : roots.find(instance.rootId()).orElse(null);
        if (root == null || !nodes.isConnected(root.node().id())) {
            return;
        }
        own.stream().filter(b -> b.view().state() == State.READY && b.view().reason() != Reason.MANUAL && b.view().rootId().equals(root.id()))
            .skip(spec.keep()).forEach(b -> delete(b.id()));
    }

    /** The most recent time at which a backup was planned. The hours are counted on the clock on the wall, so that daily ones keep their time. */
    static Instant lastSlot(Instant now, ZoneId zone, BackupSpec spec) {
        var first = FIRST_DAY.with(LocalTime.parse(spec.time()));
        var local = LocalDateTime.ofInstant(now, zone);
        long passed = Math.floorDiv(ChronoUnit.HOURS.between(first, local), spec.intervalHours());
        var slot = first.plusHours(passed * spec.intervalHours()).atZone(zone).toInstant();
        // An hour that the clock skips or repeats can put the slot ahead.
        return slot.isAfter(now) ? first.plusHours((passed - 1) * spec.intervalHours()).atZone(zone).toInstant() : slot;
    }
}
