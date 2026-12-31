package cloud.aether.controller.core;

import cloud.aether.api.model.CrashReport;
import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.LogLines;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.UpdateInstanceRequest;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Ids;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.Instance.Desired;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

/**
 * Operations on instances and every state transition. Operations only record what is wanted; the {@link Reconciler}
 * makes it happen, which keeps them valid across crashes and restarts of the controller or a node.
 */
public final class InstanceService {
    private static final Logger LOG = LoggerFactory.getLogger(InstanceService.class);

    private final InstanceRepository instances;
    private final GroupRepository groups;
    private final ClusterView view;
    private final ClusterState state;
    private final NodeGateway nodes;
    private final EventBus events;
    private final Clock clock;
    private final ReentrantLock[] locks = new ReentrantLock[64];
    private final ReentrantLock createLock = new ReentrantLock();
    private volatile Runnable wakeUp = () -> { };

    public InstanceService(InstanceRepository instances, GroupRepository groups, ClusterView view, ClusterState state, NodeGateway nodes,
                           EventBus events, Clock clock) {
        this.instances = instances;
        this.groups = groups;
        this.view = view;
        this.state = state;
        this.nodes = nodes;
        this.events = events;
        this.clock = clock;
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    /** Registers the action that makes the reconciler look at changes immediately. */
    void onChange(Runnable action) {
        wakeUp = action;
    }

    // ---- operations ----------------------------------------------------------------------------------------------

    public List<Instance> create(InstanceKind kind, CreateInstanceRequest request) {
        if (request.group() == null) {
            throw AetherException.invalid("group is required");
        }
        var group = groups.find(request.group()).filter(g -> g.kind() == kind).orElseThrow(() -> AetherException.notFound("Group", request.group()));
        int count = request.count() == null ? 1 : request.count();
        if (count < 1 || count > 100) {
            throw AetherException.invalid("count must be between 1 and 100");
        }
        var rootId = request.root() == null ? null : view.requireRoot(request.root()).id();
        createLock.lock();
        try {
            int existing = (int) instances.findByGroup(group.name()).stream()
                .filter(i -> i.desired() != Desired.DELETED && i.desired() != Desired.DRAINING).count();
            if (existing + count > group.maxServers()) {
                throw AetherException.conflict("Group '" + group.name() + "' allows " + group.maxServers() + " instances and has " + existing);
            }
            var created = new ArrayList<Instance>();
            for (int i = 0; i < count; i++) {
                created.add(create(group, rootId, request.start() == null || request.start()));
            }
            if (group.scaling().enabled()) {
                // The autoscaler would otherwise remove what the operator just asked for.
                var wanted = (int) instances.findByGroup(group.name()).stream().filter(Instance::isWanted).count();
                groups.saveScaling(group.name(), new GroupRepository.Scaling(Math.min(wanted, group.maxServers()), clock.instant()));
            }
            return created;
        } finally {
            createLock.unlock();
        }
    }

    Instance create(GroupSpec group, String rootId, boolean start) {
        createLock.lock();
        try {
            var now = clock.instant();
            var instance = new Instance(Ids.next(group.type().isProxy() ? "prx" : "srv"), nextName(group.name()), group.kind(), group.name(), group.type(),
                group.minecraftVersion(), rootId, rootId != null, start ? InstanceState.PENDING : InstanceState.STOPPED,
                start ? Desired.RUNNING : Desired.STOPPED, group.persistent(), false, 0, group.memory().max(),
                group.resources().ramLimit(), group.resources().cpuLimit(), group.resources().diskMb(), 0, null, null, now, null, null, now);
            instances.save(instance);
            events.publish(EventTypes.SERVER_CREATED, Permissions.INSTANCES_READ, view.view(instance));
            wakeUp.run();
            return instance;
        } finally {
            createLock.unlock();
        }
    }

    /** Lowest free ordinal, so names stay short on networks that scale all day. */
    private String nextName(String group) {
        var used = new HashSet<String>();
        instances.findAll().forEach(i -> used.add(i.name().toLowerCase(java.util.Locale.ROOT)));
        for (int ordinal = 1; ; ordinal++) {
            var name = group + "-" + ordinal;
            if (!used.contains(name.toLowerCase(java.util.Locale.ROOT))) {
                return name;
            }
        }
    }

    public Instance start(Instance instance) {
        return operate(instance.id(), current -> {
            if (current.desired() == Desired.DELETED || current.desired() == Desired.DRAINING) {
                throw AetherException.conflict(current.name() + " is being removed");
            }
            boolean down = current.state() == InstanceState.STOPPED || current.state() == InstanceState.CRASHED;
            var wanted = current.withDesired(current.state() == InstanceState.STOPPING ? Desired.RESTARTING : Desired.RUNNING);
            return down ? wanted.withFailure(0, null, null).withState(InstanceState.PENDING, clock.instant()) : wanted;
        });
    }

    public Instance stop(Instance instance, boolean force) {
        var updated = operate(instance.id(), current -> {
            if (current.desired() == Desired.DELETED) {
                return current;
            }
            return current.withDesired(current.desired() == Desired.DRAINING ? Desired.DELETED : Desired.STOPPED);
        });
        if (force && updated.state().isActive()) {
            send(updated, new NodeMessages.StopInstance(updated.id(), true, "killed by operator"), Void.class).join();
        }
        return updated;
    }

    public Instance restart(Instance instance) {
        return operate(instance.id(), current -> switch (current.state()) {
            case STOPPED, CRASHED -> current.withDesired(Desired.RUNNING).withFailure(0, null, null).withState(InstanceState.PENDING, clock.instant());
            default -> {
                if (!current.isWanted()) {
                    throw AetherException.conflict(current.name() + " is being stopped");
                }
                yield current.withDesired(current.state() == InstanceState.PENDING ? Desired.RUNNING : Desired.RESTARTING);
            }
        });
    }

    public Instance delete(Instance instance) {
        return operate(instance.id(), current -> current.withDesired(Desired.DELETED));
    }

    /** Removes the instance once its players have left or {@code timeout} has passed. */
    public Instance drain(Instance instance, Duration timeout) {
        return operate(instance.id(), current -> {
            if (!current.isWanted()) {
                return current;
            }
            if (current.state() == InstanceState.PENDING || current.state() == InstanceState.CRASHED) {
                return current.withDesired(Desired.DELETED);
            }
            return current.withDesired(Desired.DRAINING).withFailure(current.crashes(), current.lastError(), clock.instant().plus(timeout));
        });
    }

    public Instance update(Instance instance, UpdateInstanceRequest request) {
        if (!instance.persistent() && (request.memoryMb() != null || request.ramLimitMb() != null || request.cpuLimit() != null)) {
            throw AetherException.invalid("Resources of dynamic instances are defined by their group");
        }
        var updated = operate(instance.id(), current -> {
            int memory = request.memoryMb() == null ? current.memoryMb() : request.memoryMb();
            int ram = request.ramLimitMb() == null ? Math.max(current.ramLimitMb(), memory) : request.ramLimitMb();
            double cpu = request.cpuLimit() == null ? current.cpuLimit() : request.cpuLimit();
            if (memory < 128 || ram < memory || cpu < 0.1 || cpu > 512) {
                throw AetherException.invalid("Resources must satisfy 128 <= memoryMb <= ramLimitMb and 0.1 <= cpuLimit <= 512");
            }
            return current.withLimits(memory, ram, cpu, request.maintenance() == null ? current.maintenance() : request.maintenance());
        });
        if (updated.maintenance() != instance.maintenance() && updated.state().isActive()) {
            pushMetadata(updated);
        }
        return updated;
    }

    void pushMetadata(Instance instance) {
        var group = groups.find(instance.group());
        send(instance, new NodeMessages.InstanceMetadata(instance.id(), isInMaintenance(instance, group), group.map(GroupSpec::variables).orElse(java.util.Map.of())), Void.class)
            .exceptionally(e -> null);
    }

    void reconcileSoon() {
        wakeUp.run();
    }

    /**
     * Makes running instances persistent. The {@link Reconciler} does the same for those that cannot be asked now.
     *
     * @throws AetherException if an agent is too old to keep files of a server that runs
     */
    void keepFiles(List<Instance> members) {
        var requests = new LinkedHashMap<Instance, CompletableFuture<Void>>();
        members.stream().filter(i -> !i.persistent() && i.state().isActive() && (i.isWanted() || i.desired() == Desired.STOPPED))
            .forEach(i -> requests.put(i, requestKeepFiles(i)));
        var outdated = new TreeSet<String>();
        requests.forEach((instance, request) -> {
            try {
                request.join();
                filesAreKept(instance);
            } catch (RuntimeException e) {
                if (AetherException.unwrap(e) instanceof AetherException known && known.code() == ErrorCode.UNSUPPORTED) {
                    outdated.add(view.requireRoot(instance.rootId()).name());
                }
            }
        });
        if (!outdated.isEmpty()) {
            throw AetherException.conflict("The node agent on " + String.join(", ", outdated) + " is too old to keep the files of servers that already "
                + "run. Upgrade it first, or stop these servers");
        }
    }

    /** Asks the node to keep the files of a running instance. {@link #filesAreKept} has to follow when it has agreed. */
    CompletableFuture<Void> requestKeepFiles(Instance instance) {
        return send(instance, new NodeMessages.KeepFiles(instance.id()), Void.class);
    }

    void filesAreKept(Instance instance) {
        mutate(instance.id(), i -> Objects.equals(i.rootId(), instance.rootId()) ? i.withPersistence(true, true) : i);
    }

    static boolean isInMaintenance(Instance instance, Optional<GroupSpec> group) {
        return instance.maintenance() || instance.desired() == Desired.DRAINING || group.map(GroupSpec::maintenance).orElse(false);
    }

    public CompletableFuture<Void> command(Instance instance, String command) {
        if (command == null || command.isBlank() || command.length() > 1000 || command.chars().anyMatch(c -> c < 0x20)) {
            throw AetherException.invalid("command must be a single line of at most 1000 characters");
        }
        requireActive(instance);
        return send(instance, new NodeMessages.ConsoleCommand(instance.id(), command), Void.class);
    }

    public CompletableFuture<LogLines> logs(Instance instance, int lines) {
        if (instance.rootId() == null) {
            return CompletableFuture.completedFuture(new LogLines(instance.id(), List.of()));
        }
        return send(instance, new NodeMessages.FetchLogs(instance.id(), Math.clamp(lines, 1, 5000)), LogLines.class);
    }

    /** Sends a request to the node that hosts the instance. */
    public <T> CompletableFuture<T> send(Instance instance, Object message, Class<T> type) {
        if (instance.rootId() == null) {
            return CompletableFuture.failedFuture(new AetherException(ErrorCode.CONFLICT, instance.name() + " is not assigned to a root"));
        }
        return nodes.request(view.requireRoot(instance.rootId()).node().id(), message, type);
    }

    private static void requireActive(Instance instance) {
        if (instance.state() != InstanceState.RUNNING && instance.state() != InstanceState.STARTING) {
            throw AetherException.conflict(instance.name() + " is not running");
        }
    }

    // ---- transitions ---------------------------------------------------------------------------------------------

    private Instance operate(String id, UnaryOperator<Instance> change) {
        var updated = mutate(id, change).orElseThrow(() -> AetherException.notFound("Instance", id));
        wakeUp.run();
        return updated;
    }

    /** Applies a change under the instance's lock, stores it and announces a changed state. */
    Optional<Instance> mutate(String id, UnaryOperator<Instance> change) {
        Instance before;
        Instance after;
        var lock = locks[Math.floorMod(id.hashCode(), locks.length)];
        lock.lock();
        try {
            before = instances.find(id).filter(i -> i.id().equals(id)).orElse(null);
            if (before == null) {
                return Optional.empty();
            }
            after = change.apply(before);
            if (after.equals(before)) {
                return Optional.of(before);
            }
            instances.save(after);
        } finally {
            lock.unlock();
        }
        if (before.state() != after.state()) {
            announce(after);
        }
        return Optional.of(after);
    }

    private void announce(Instance instance) {
        LOG.info("{} is {}{}", instance.name(), instance.state(), instance.state() == InstanceState.CRASHED ? ": " + instance.lastError() : "");
        var data = view.view(instance);
        events.publish(EventTypes.INSTANCE_STATE_CHANGED, Permissions.INSTANCES_READ, data);
        if (instance.kind() == InstanceKind.PROXY) {
            events.publish(EventTypes.PROXY_STATUS_CHANGED, Permissions.INSTANCES_READ, data);
        }
        var type = switch (instance.state()) {
            case RUNNING -> EventTypes.SERVER_STARTED;
            case STOPPED -> EventTypes.SERVER_STOPPED;
            case CRASHED -> EventTypes.SERVER_CRASHED;
            default -> null;
        };
        if (type != null) {
            events.publish(type, Permissions.INSTANCES_READ, data);
        }
    }

    /** Deletes the record after the node has removed the files. */
    void remove(Instance instance) {
        if (instances.delete(instance.id())) {
            state.forgetInstance(instance.id());
            events.publish(EventTypes.SERVER_DELETED, Permissions.INSTANCES_READ, view.view(instance));
            wakeUp.run();
        }
    }

    /** Handles a state report from the node on {@code root}. Reports about instances of other roots are ignored. */
    void onNodeState(Root root, NodeMessages.InstanceStateChanged report) {
        var crashed = new CrashReport[1];
        mutate(report.instanceId(), current -> {
            if (!root.id().equals(current.rootId())) {
                LOG.warn("Node {} reported {} for {}, which runs elsewhere", root.name(), report.state(), current.name());
                return current;
            }
            return switch (report.state()) {
                case CRASHED -> {
                    crashed[0] = new CrashReport(Ids.next("crash"), current.id(), current.name(), current.group(), root.id(), report.exitCode(),
                        report.message(), report.logTail() == null ? List.of() : report.logTail(), clock.instant());
                    yield failed(current, report.message());
                }
                case RUNNING -> current.withFailure(current.crashes(), null, current.notBefore()).withState(InstanceState.RUNNING, clock.instant());
                case PREPARING, STARTING, STOPPING, STOPPED -> current.withState(report.state(), clock.instant());
                case PENDING, LOST -> current;
            };
        });
        if (crashed[0] != null) {
            instances.insertCrash(crashed[0]);
        }
        wakeUp.run();
    }

    /** Records a crash and plans the next attempt with increasing pauses. */
    Instance failed(Instance instance, String reason) {
        var recovery = groups.find(instance.group()).map(GroupSpec::recovery).orElseThrow();
        var now = clock.instant();
        boolean recent = instance.crashes() > 0 && instance.stoppedAt() != null
            && instance.stoppedAt().isAfter(now.minusSeconds(recovery.crashWindowSeconds()));
        int crashes = recent ? instance.crashes() + 1 : 1;
        boolean retry = recovery.restartOnCrash() && crashes < recovery.maxCrashes();
        Instant next = retry ? now.plusSeconds(Math.min(120, 5L << Math.min(crashes - 1, 5))) : null;
        var text = reason == null ? "The process ended unexpectedly" : reason;
        return instance.withState(InstanceState.CRASHED, now)
            .withFailure(crashes, retry || !recovery.restartOnCrash() ? text : text + " (gave up after " + crashes + " crashes)", next);
    }

    /**
     * Compares the node's instances with the records after a (re)connect.
     *
     * @return instances the node must remove because they were replaced or deleted meanwhile
     */
    List<String> onSnapshot(Root root, List<NodeMessages.InstanceReport> reports) {
        var discard = new ArrayList<String>();
        var reported = new HashSet<String>();
        for (var report : reports) {
            reported.add(report.instanceId());
            var known = mutate(report.instanceId(), current -> root.id().equals(current.rootId()) && current.desired() != Desired.DELETED
                ? current.withState(report.state(), clock.instant()) : current);
            // What was deleted meanwhile follows as an ordinary deletion.
            if (known.isEmpty() || !root.id().equals(known.get().rootId())) {
                discard.add(report.instanceId());
            }
        }
        for (var instance : instances.findByRoot(root.id())) {
            if (!reported.contains(instance.id()) && (instance.state().isActive() || instance.state() == InstanceState.LOST)) {
                mutate(instance.id(), current -> !current.isWanted() ? current.withState(InstanceState.STOPPED, clock.instant())
                    // The node had not started it yet, or was shutting down when it was asked to. That is no failure of the server.
                    : current.state() == InstanceState.PREPARING ? current.withState(InstanceState.PENDING, clock.instant())
                    : failed(current, "The node no longer runs this instance"));
            }
        }
        wakeUp.run();
        return discard;
    }

    /** The root is unreachable: its instances may still run, but nobody knows. */
    void onRootLost(Root root) {
        for (var instance : instances.findByRoot(root.id())) {
            if (instance.state().isActive()) {
                mutate(instance.id(), current -> current.state().isActive() ? current.withState(InstanceState.LOST, clock.instant()) : current);
            }
        }
        wakeUp.run();
    }
}
