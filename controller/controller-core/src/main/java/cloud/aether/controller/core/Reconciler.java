package cloud.aether.controller.core;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.RecoverySpec.RootFailurePolicy;
import cloud.aether.api.model.RootState;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Drives the real state of all instances towards the wanted one. Each pass looks at the complete state, so a missed event
 * or a restart in the middle of an operation only delays the work. Passes never overlap; slow node requests run
 * asynchronously.
 */
public final class Reconciler {
    private static final Logger LOG = LoggerFactory.getLogger(Reconciler.class);
    private static final Duration RETRY = Duration.ofSeconds(10);

    private final InstanceRepository instances;
    private final GroupRepository groups;
    private final InstanceService service;
    private final ClusterView view;
    private final ClusterState state;
    private final Scheduler scheduler;
    private final TemplateService templates;
    private final Settings settings;
    private final NodeGateway nodes;
    private final ExecutorService workers;
    private final CoreConfig config;
    private final Clock clock;
    /** Not a monitor: on Java 21 a virtual thread that waits inside one keeps its carrier thread, and all of them could end up waiting. */
    private final ReentrantLock lock = new ReentrantLock();
    /** Requests on their way, with the time after which they are repeated. */
    private final Map<String, Instant> inFlight = new ConcurrentHashMap<>();
    /** Instances that need not wait before a stop: their agent is too old to keep files, or does not run them. */
    private final Set<String> notKept = ConcurrentHashMap.newKeySet();

    public Reconciler(InstanceRepository instances, GroupRepository groups, InstanceService service, ClusterView view, ClusterState state,
                      Scheduler scheduler, TemplateService templates, Settings settings, NodeGateway nodes, ExecutorService workers, CoreConfig config,
                      Clock clock) {
        this.instances = instances;
        this.groups = groups;
        this.service = service;
        this.view = view;
        this.state = state;
        this.scheduler = scheduler;
        this.templates = templates;
        this.settings = settings;
        this.nodes = nodes;
        this.workers = workers;
        this.config = config;
        this.clock = clock;
    }

    public void run() {
        run(() -> { });
    }

    /** @param begins called when the pass begins to look at the state; changes before that moment are part of it */
    public void run(Runnable begins) {
        lock.lock();
        try {
            begins.run();
            pass();
        } finally {
            lock.unlock();
        }
    }

    private void pass() {
        var specs = groups.findAll().stream().collect(Collectors.toMap(GroupSpec::name, g -> g));
        var all = instances.findAll();
        var roots = view.candidates(all).stream().collect(Collectors.toMap(c -> c.root().id(), c -> c.root()));
        drainRoots(all, roots, specs);
        for (var instance : all) {
            try {
                reconcile(instance, specs.get(instance.group()), roots.get(instance.rootId()), all);
            } catch (RuntimeException e) {
                LOG.error("Cannot reconcile {}", instance.name(), e);
            }
        }
        for (var group : specs.values()) {
            try {
                resize(group);
            } catch (RuntimeException e) {
                LOG.error("Cannot size group {}", group.name(), e);
            }
        }
        startPending(specs);
        inFlight.values().removeIf(deadline -> deadline.isBefore(clock.instant()));
    }

    /** Moves dynamic instances away from draining roots. Persistent ones hold data and stay until the operator acts. */
    private void drainRoots(List<Instance> all, Map<String, Root> roots, Map<String, GroupSpec> specs) {
        for (var instance : all) {
            var root = roots.get(instance.rootId());
            if (root != null && root.state() == RootState.DRAINING && instance.isWanted() && !holdsData(instance, specs.get(instance.group()))
                && instance.state() != InstanceState.LOST) {
                service.drain(instance, Duration.ofSeconds(config.drainTimeoutSeconds()));
                var group = groups.find(instance.group()).orElseThrow();
                if (!group.autoStart()) {
                    // Groups that size themselves replace it anyway.
                    service.create(group, null, true);
                }
            }
        }
    }

    private void reconcile(Instance instance, GroupSpec group, Root root, List<Instance> all) {
        var now = clock.instant();
        if (instance.persistent() != group.persistent() && !followGroup(instance, group, root, now)) {
            return;
        }
        switch (instance.desired()) {
            case RUNNING -> {
                switch (instance.state()) {
                    case STOPPED -> service.mutate(instance.id(), i -> i.state() == InstanceState.STOPPED && i.desired() == Desired.RUNNING
                        ? i.withState(InstanceState.PENDING, now) : i);
                    case CRASHED -> {
                        if (instance.notBefore() != null && !instance.notBefore().isAfter(now)) {
                            service.mutate(instance.id(), i -> i.state() == InstanceState.CRASHED ? i.withState(InstanceState.PENDING, now) : i);
                        }
                    }
                    case LOST -> replaceLost(instance, group, now);
                    default -> { }
                }
            }
            case RESTARTING -> {
                switch (instance.state()) {
                    case STOPPED, CRASHED, PENDING -> service.mutate(instance.id(), i -> i.withDesired(Desired.RUNNING).withFailure(0, null, null)
                        .withState(InstanceState.PENDING, now));
                    case STARTING, RUNNING, PREPARING -> stop(instance, "restart");
                    case LOST -> replaceLost(instance, group, now);
                    case STOPPING -> { }
                }
            }
            case STOPPED -> {
                switch (instance.state()) {
                    case PENDING, CRASHED -> service.mutate(instance.id(), i -> i.desired() == Desired.STOPPED ? i.withState(InstanceState.STOPPED, now) : i);
                    case STARTING, RUNNING, PREPARING -> stop(instance, "stopped by operator");
                    default -> { }
                }
            }
            case DRAINING -> {
                boolean alternative = all.stream().anyMatch(i -> i.group().equals(instance.group()) && i.isWanted() && i.state() == InstanceState.RUNNING);
                boolean expired = instance.notBefore() != null && !instance.notBefore().isAfter(now);
                boolean empty = state.players(instance.id()) == 0;
                if (!instance.state().isActive() || expired || empty && (alternative || !group.autoStart())) {
                    service.mutate(instance.id(), i -> i.withDesired(Desired.DELETED));
                    delete(instance, root);
                }
            }
            case DELETED -> delete(instance, root);
        }
    }

    /** Until an instance has followed a change of its group, the careful treatment applies to it. */
    private static boolean holdsData(Instance instance, GroupSpec group) {
        return instance.persistent() || group.persistent();
    }

    /**
     * Lets an instance follow a group that has become persistent, or no longer is. The record changes only after the node has done its part, so it
     * never calls an instance disposable whose files still matter.
     *
     * @return whether the usual work on the instance can go on
     */
    private boolean followGroup(Instance instance, GroupSpec group, Root root, Instant now) {
        if (instance.desired() == Desired.DELETED || instance.desired() == Desired.DRAINING) {
            return true;
        }
        if (group.persistent()) {
            if (instance.state() == InstanceState.LOST) {
                return true;
            }
            if (instance.state().isActive()) {
                keepFiles(instance);
                // A stop would delete them.
                return notKept.contains(instance.id());
            }
            // It has ended, and its files with it. The next start creates those that stay.
            if (notKept.remove(instance.id()) || !inFlight.containsKey("keep:" + instance.id())) {
                service.mutate(instance.id(), i -> i.state().isActive() ? i : i.withPersistence(true, i.pinnedRoot()));
            }
            return true;
        }
        if (instance.state() != InstanceState.PENDING || instance.desired() != Desired.RUNNING) {
            return true;
        }
        if (instance.notBefore() == null || !instance.notBefore().isAfter(now)) {
            setFilesAside(instance, root);
        }
        return true;
    }

    private void keepFiles(Instance instance) {
        if (begin("keep:", instance, RETRY)) {
            service.requestKeepFiles(instance).whenCompleteAsync((ok, error) -> {
                if (error == null) {
                    service.filesAreKept(instance);
                    notKept.remove(instance.id());
                    inFlight.remove("keep:" + instance.id());
                    service.reconcileSoon();
                } else if (hasCode(error, ErrorCode.UNSUPPORTED)) {
                    if (notKept.add(instance.id())) {
                        LOG.warn("The node agent of {} is too old to keep the files of a running server. They are kept from its next start", instance.name());
                    }
                } else if (hasCode(error, ErrorCode.NOT_FOUND)) {
                    // The node does not run it, and says so when it is asked to stop it.
                    notKept.add(instance.id());
                } else if (!isUnavailable(error)) {
                    LOG.warn("Keeping the files of {} failed and is tried again: {}", instance.name(), AetherException.describe(error));
                }
            }, workers);
        }
    }

    private void setFilesAside(Instance instance, Root root) {
        if (root == null) {
            service.mutate(instance.id(), i -> i.withPersistence(false, false));
            return;
        }
        if (!nodes.isConnected(root.node().id())) {
            postpone(instance, "Waits for " + root.name() + ", where its files have to be set aside because its group is no longer persistent");
            return;
        }
        if (begin("aside:", instance, RETRY.multipliedBy(9))) {
            nodes.request(root.node().id(), new NodeMessages.SetFilesAside(instance.id(), instance.name()), Void.class, RETRY.multipliedBy(9))
                .whenCompleteAsync((ok, error) -> {
                    if (error == null) {
                        service.mutate(instance.id(), i -> i.state() == InstanceState.PENDING ? i.withPersistence(false, false) : i);
                    } else {
                        postpone(instance, hasCode(error, ErrorCode.UNSUPPORTED) ? "Upgrade the node agent on " + root.name() + ": it is too old to set the files of this server aside"
                            : "Its files cannot be set aside: " + AetherException.describe(error));
                    }
                    inFlight.remove("aside:" + instance.id());
                    service.reconcileSoon();
                }, workers);
        }
    }

    private void replaceLost(Instance instance, GroupSpec group, Instant now) {
        boolean data = holdsData(instance, group);
        var policy = group.recovery().onRootFailure() != null || !data ? group.rootFailurePolicy() : RootFailurePolicy.WAIT;
        if (policy != RootFailurePolicy.REPROVISION
            || instance.stateSince().plusSeconds(group.recovery().rootFailureDelaySeconds()).isAfter(now)) {
            return;
        }
        if (data) {
            // Without a record its node sets the files aside when it returns, instead of deleting them.
            service.remove(instance);
        } else {
            service.mutate(instance.id(), i -> i.state() == InstanceState.LOST ? i.withDesired(Desired.DELETED) : i);
        }
        var replacement = service.create(group, null, true);
        LOG.warn("{} was lost with its root and is replaced by {}", instance.name(), replacement.name());
    }

    private boolean begin(String operation, Instance instance, Duration timeout) {
        return inFlight.putIfAbsent(operation + instance.id(), clock.instant().plus(timeout)) == null;
    }

    private void stop(Instance instance, String reason) {
        if (begin("stop:", instance, RETRY)) {
            service.send(instance, new NodeMessages.StopInstance(instance.id(), false, reason), Void.class).whenCompleteAsync((ok, error) -> {
                if (error != null && !isUnavailable(error)) {
                    LOG.warn("Stopping {} failed: {}", instance.name(), AetherException.describe(error));
                }
            }, workers);
        }
    }

    private void delete(Instance instance, Root root) {
        if (root == null || instance.state() == InstanceState.PENDING && !instance.persistent()) {
            service.remove(instance);
            return;
        }
        if (nodes.isConnected(root.node().id()) && begin("delete:", instance, RETRY.multipliedBy(9))) {
            nodes.request(root.node().id(), new NodeMessages.DeleteInstance(instance.id()), Void.class, RETRY.multipliedBy(9))
                .whenCompleteAsync((ok, error) -> {
                    inFlight.remove("delete:" + instance.id());
                    if (error == null) {
                        service.remove(instance);
                    } else if (!isUnavailable(error)) {
                        LOG.warn("Deleting {} failed: {}", instance.name(), AetherException.describe(error));
                    }
                }, workers);
        }
    }

    private static boolean isUnavailable(Throwable error) {
        return hasCode(error, ErrorCode.NODE_UNAVAILABLE);
    }

    private static boolean hasCode(Throwable error, ErrorCode code) {
        return AetherException.unwrap(error) instanceof AetherException e && e.code() == code;
    }

    /** Creates missing instances of a group and removes surplus ones. */
    private void resize(GroupSpec group) {
        var members = instances.findByGroup(group.name());
        var manual = group.scaling().manualCount();
        if (!group.autoStart() && manual == null) {
            return;
        }
        // Stopped persistent instances still belong to the group: replacing them would create empty worlds.
        var counted = members.stream().filter(i -> holdsData(i, group) ? i.desired() != Desired.DELETED : i.isWanted()).toList();
        int target = Math.min(group.maxServers(), Math.max(manual == null ? group.minServers() : manual,
            manual == null && group.scaling().enabled() ? groups.scaling(group.name()).map(GroupRepository.Scaling::target).orElse(0) : 0));
        for (int i = counted.size(); i < target; i++) {
            service.create(group, null, true);
        }
        boolean mayShrink = !group.persistent() && (group.scaling().enabled() || manual != null || counted.size() > group.maxServers());
        if (mayShrink && counted.size() > target) {
            counted.stream().filter(i -> !i.persistent())
                .sorted(Comparator.comparing((Instance i) -> i.state() == InstanceState.RUNNING)
                    .thenComparing(i -> state.players(i.id())).thenComparing(Instance::createdAt, Comparator.reverseOrder()))
                .limit(counted.size() - target)
                .forEach(i -> service.drain(i, Duration.ofSeconds(config.drainTimeoutSeconds())));
        }
    }

    private void startPending(Map<String, GroupSpec> specs) {
        var now = clock.instant();
        var all = instances.findAll();
        var pending = all.stream()
            .filter(i -> i.state() == InstanceState.PENDING && i.desired() == Desired.RUNNING && (i.notBefore() == null || !i.notBefore().isAfter(now)))
            .sorted(Comparator.comparing((Instance i) -> -specs.get(i.group()).priority()).thenComparing(Instance::createdAt)).toList();
        if (pending.isEmpty()) {
            return;
        }
        var candidates = new ArrayList<>(view.candidates(all));
        for (var instance : pending) {
            if (instance.persistent() != specs.get(instance.group()).persistent()) {
                continue; // It follows its group first, see followGroup.
            }
            try {
                place(instance, specs.get(instance.group()), candidates);
            } catch (RuntimeException e) {
                postpone(instance, AetherException.describe(e));
                if (!(e instanceof AetherException)) {
                    LOG.error("Cannot start {}", instance.name(), e);
                }
            }
        }
    }

    private void postpone(Instance instance, String reason) {
        service.mutate(instance.id(), i -> i.withFailure(i.crashes(), reason, clock.instant().plus(RETRY.dividedBy(2))));
    }

    /** @param candidates the roots and what runs on them; updated with the new instance */
    private void place(Instance pending, GroupSpec group, List<Scheduler.Candidate> candidates) {
        var network = settings.network();
        if (!group.type().isProxy() && !network.eulaAccepted()) {
            postpone(pending, "Accept the Minecraft EULA in the system settings (aether settings --accept-eula) before starting servers");
            return;
        }
        var layers = templates.resolve(group, pending.name());
        // Dynamic instances follow their group; persistent ones keep the limits set on them.
        var wanted = pending.persistent() ? pending : pending.withLimits(group.memory().max(), group.resources().ramLimit(),
            group.resources().cpuLimit(), pending.maintenance());
        var decision = scheduler.place(group, new Scheduler.Needs(wanted.ramLimitMb(), wanted.cpuLimit(), wanted.diskMb()), candidates,
            pending.pinnedRoot() ? pending.rootId() : null);
        if (decision.root() == null) {
            postpone(pending, decision.explain());
            return;
        }
        var root = decision.root();
        var candidate = candidates.stream().filter(c -> c.root().id().equals(root.id())).findFirst().orElseThrow();
        int port = choosePort(group, root, candidate.instances(), pending);
        var placed = service.mutate(pending.id(), i -> i.state() != InstanceState.PENDING || i.desired() != Desired.RUNNING ? i
            : i.withLimits(wanted.memoryMb(), wanted.ramLimitMb(), wanted.cpuLimit(), i.maintenance()).withPlacement(root.id(), port, group.minecraftVersion())
                .withFailure(i.crashes(), null, null).withState(InstanceState.PREPARING, clock.instant()));
        if (placed.isEmpty() || placed.get().state() != InstanceState.PREPARING) {
            return;
        }
        var instance = placed.get();
        var occupants = new ArrayList<>(candidate.instances());
        occupants.removeIf(i -> i.id().equals(instance.id()));
        occupants.add(instance);
        candidates.set(candidates.indexOf(candidate), new Scheduler.Candidate(candidate.root(), candidate.status(), candidate.usage(), occupants));
        LOG.info("Starting {} on {} (port {})", instance.name(), root.name(), port);
        nodes.request(root.node().id(), startMessage(instance, group, layers, network), Void.class).whenCompleteAsync((ok, error) -> {
            if (error != null && !isUnavailable(error)) {
                // A lost connection is resolved by the snapshot after the reconnect; everything else is a refusal.
                service.onNodeState(root, new NodeMessages.InstanceStateChanged(instance.id(), InstanceState.CRASHED, null,
                    "The node refused to start it: " + AetherException.describe(error), List.of(), clock.instant()));
            }
        }, workers);
    }

    private NodeMessages.StartInstance startMessage(Instance instance, GroupSpec group, TemplateService.Resolved layers, NetworkSettings network) {
        var variables = new HashMap<>(layers.variables());
        variables.put("aether.network", network.name());
        return new NodeMessages.StartInstance(instance.id(), instance.name(), instance.group(), instance.software(), instance.version(), group.build(),
            instance.port(), "0.0.0.0", Math.min(group.memory().min(), instance.memoryMb()), instance.memoryMb(), instance.cpuLimit(),
            group.scaling().maxPlayers(), instance.persistent(), InstanceService.isInMaintenance(instance, java.util.Optional.of(group)),
            layers.layers(), group.jvmArgs(), group.properties(), variables, settings.forwardingSecret(), network.eulaAccepted(),
            group.startupTimeoutSeconds(), group.stopTimeoutSeconds());
    }

    /** Keeps the previous port when possible; after a crash another one is used in case the old one is taken. */
    static int choosePort(GroupSpec group, Root root, List<Instance> occupants, Instance instance) {
        boolean own = group.ports().start() != 0;
        int start = own ? group.ports().start() : root.limits().portStart();
        int end = own ? group.ports().end() : root.limits().portEnd();
        var used = occupants.stream().filter(i -> !i.id().equals(instance.id())).map(Instance::port).collect(Collectors.toSet());
        boolean sameRoot = root.id().equals(instance.rootId());
        if (sameRoot && instance.crashes() == 0 && instance.port() >= start && instance.port() <= end && !used.contains(instance.port())) {
            return instance.port();
        }
        for (int port = start; port <= end; port++) {
            if (!used.contains(port) && !(sameRoot && instance.crashes() > 0 && port == instance.port() && end > start)) {
                return port;
            }
        }
        throw new AetherException(ErrorCode.NO_CAPACITY, "All ports from " + start + " to " + end + " on " + root.name() + " are in use");
    }
}
