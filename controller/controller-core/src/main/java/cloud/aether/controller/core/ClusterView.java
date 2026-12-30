package cloud.aether.controller.core;

import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.NodeView;
import cloud.aether.api.model.RootView;
import cloud.aether.api.model.SystemStatistics;
import cloud.aether.common.AetherException;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Read side: combines stored facts with live measurements. */
public final class ClusterView {
    private final RootRepository roots;
    private final InstanceRepository instances;
    private final ClusterState state;

    public ClusterView(RootRepository roots, InstanceRepository instances, ClusterState state) {
        this.roots = roots;
        this.instances = instances;
        this.state = state;
    }

    /** Whether the instance holds memory, CPU and its port on a root. */
    static boolean occupies(Instance instance) {
        return instance.rootId() != null && (instance.state().isActive() || instance.state() == InstanceState.LOST);
    }

    public List<Scheduler.Candidate> candidates() {
        return candidates(instances.findAll());
    }

    List<Scheduler.Candidate> candidates(List<Instance> all) {
        var byRoot = all.stream().filter(ClusterView::occupies).collect(Collectors.groupingBy(Instance::rootId));
        return roots.findAll().stream().map(root -> new Scheduler.Candidate(root, state.status(root),
            state.node(root.node().id()).map(ClusterState.NodeRuntime::usage).orElse(null), byRoot.getOrDefault(root.id(), List.of()))).toList();
    }

    public Root requireRoot(String idOrName) {
        return roots.find(idOrName).orElseThrow(() -> AetherException.notFound("Root", idOrName));
    }

    public List<RootView> roots() {
        return candidates().stream().map(this::toView).toList();
    }

    public RootView root(String idOrName) {
        var id = requireRoot(idOrName).id();
        return candidates().stream().filter(c -> c.root().id().equals(id)).findFirst().map(this::toView)
            .orElseThrow(() -> AetherException.notFound("Root", idOrName));
    }

    private RootView toView(Scheduler.Candidate c) {
        var root = c.root();
        var runtime = state.node(root.node().id());
        int proxies = (int) c.instances().stream().filter(i -> i.kind() == InstanceKind.PROXY).count();
        var allocation = new RootView.Allocation(c.instances().size() - proxies, proxies, c.allocatedMemoryMb(), c.allocatableMemoryMb(),
            c.allocatedCpu(), c.allocatableCpu(), c.allocatedDiskMb());
        return new RootView(root.id(), root.name(), root.description(), root.hostname(), root.publicAddress(), root.privateAddress(), root.network(),
            root.region(), root.latitude(), root.longitude(), root.tags(), root.groups(), root.priority(), root.state(), c.status(), root.node().id(),
            root.hardware(), c.usage(), allocation, root.limits(),
            runtime.map(ClusterState.NodeRuntime::lastHeartbeat).orElse(root.node().lastHeartbeat()), root.createdAt());
    }

    public List<NodeView> nodes() {
        return candidates().stream().map(this::toNode).toList();
    }

    public NodeView node(String idOrName) {
        return candidates().stream().filter(c -> c.root().node().id().equals(idOrName) || c.root().name().equalsIgnoreCase(idOrName)
                || c.root().id().equals(idOrName)).findFirst().map(this::toNode)
            .orElseThrow(() -> AetherException.notFound("Node", idOrName));
    }

    private NodeView toNode(Scheduler.Candidate c) {
        var node = c.root().node();
        var runtime = state.node(node.id());
        return new NodeView(node.id(), c.root().name(), c.root().id(), c.status(), runtime.map(ClusterState.NodeRuntime::remoteAddress).orElse(null),
            node.agentVersion(), node.protocolVersion(), c.usage(), c.instances().size(),
            runtime.map(ClusterState.NodeRuntime::connectedSince).orElse(null),
            runtime.map(ClusterState.NodeRuntime::lastHeartbeat).orElse(node.lastHeartbeat()), node.enrolledAt());
    }

    public List<InstanceView> instances(InstanceKind kind) {
        var byId = rootsById();
        return instances.findAll().stream().filter(i -> i.kind() == kind).map(i -> toView(i, byId.get(i.rootId()))).toList();
    }

    public List<InstanceView> instancesOf(Root root) {
        return instances.findByRoot(root.id()).stream().map(i -> toView(i, root)).toList();
    }

    public Instance requireInstance(InstanceKind kind, String idOrName) {
        return instances.find(idOrName).filter(i -> kind == null || i.kind() == kind)
            .orElseThrow(() -> AetherException.notFound(kind == InstanceKind.PROXY ? "Proxy" : "Server", idOrName));
    }

    public InstanceView view(Instance instance) {
        return toView(instance, instance.rootId() == null ? null : roots.find(instance.rootId()).orElse(null));
    }

    private Map<String, Root> rootsById() {
        return roots.findAll().stream().collect(Collectors.toMap(Root::id, Function.identity()));
    }

    private InstanceView toView(Instance i, Root root) {
        var address = root == null ? null : root.publicAddress() != null ? root.publicAddress() : root.privateAddress();
        var desired = switch (i.desired()) {
            case RUNNING, RESTARTING -> InstanceState.RUNNING;
            case STOPPED, DRAINING, DELETED -> InstanceState.STOPPED;
        };
        return new InstanceView(i.id(), i.name(), i.kind(), i.group(), i.software(), i.version(), i.rootId(), root == null ? null : root.name(),
            i.state(), desired, i.persistent(), i.maintenance() || i.desired() == Instance.Desired.DRAINING, address, i.port(), i.memoryMb(),
            i.ramLimitMb(), i.cpuLimit(), i.state() == InstanceState.RUNNING || i.state() == InstanceState.STARTING ? state.stats(i.id()).orElse(null) : null,
            i.lastError(), i.crashes(), i.createdAt(), i.startedAt(), i.stoppedAt());
    }

    public SystemStatistics statistics(int players) {
        var candidates = candidates();
        var all = instances.findAll();
        int online = 0;
        int cores = 0;
        double cpu = 0;
        long memoryTotal = 0;
        long memoryUsed = 0;
        long allocated = 0;
        long allocatable = 0;
        long diskTotal = 0;
        long diskUsed = 0;
        long rx = 0;
        long tx = 0;
        for (var c : candidates) {
            if (c.status() != NodeStatus.ONLINE) {
                continue;
            }
            online++;
            allocated += c.allocatedMemoryMb();
            allocatable += c.allocatableMemoryMb();
            if (c.usage() != null && c.root().hardware() != null) {
                int count = c.root().hardware().cpuCores();
                cores += count;
                cpu += c.usage().cpuPercent() * count;
                memoryTotal += c.usage().memoryTotalMb();
                memoryUsed += c.usage().memoryUsedMb();
                diskTotal += c.usage().diskTotalMb();
                diskUsed += c.usage().diskUsedMb();
                rx += c.usage().rxBytesPerSecond();
                tx += c.usage().txBytesPerSecond();
            }
        }
        var servers = all.stream().filter(i -> i.kind() == InstanceKind.SERVER).toList();
        var proxies = all.stream().filter(i -> i.kind() == InstanceKind.PROXY).toList();
        return new SystemStatistics(candidates.size(), online, candidates.size(), online, servers.size(), running(servers), proxies.size(),
            running(proxies), players, cores, cores == 0 ? 0 : cpu / cores, memoryTotal, memoryUsed, allocated, allocatable, diskTotal, diskUsed, rx, tx);
    }

    private static int running(List<Instance> list) {
        return (int) list.stream().filter(i -> i.state() == InstanceState.RUNNING).count();
    }
}
