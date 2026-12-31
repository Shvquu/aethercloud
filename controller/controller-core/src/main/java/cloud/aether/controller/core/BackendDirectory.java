package cloud.aether.controller.core;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.protocol.message.Backends;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Keeps every node with instances informed about the reachable backend servers. A node gets one full snapshot and then
 * only differences; changes within one interval are combined, so player movements do not cause a message each.
 */
public final class BackendDirectory {
    private final InstanceRepository instances;
    private final GroupRepository groups;
    private final RootRepository roots;
    private final ClusterState state;
    private final NodeGateway nodes;
    /** Not a monitor: on Java 21 a virtual thread that waits inside one keeps its carrier thread, and all of them could end up waiting. */
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, Backends.Snapshot> sent = new ConcurrentHashMap<>();

    public BackendDirectory(InstanceRepository instances, GroupRepository groups, RootRepository roots, ClusterState state, NodeGateway nodes) {
        this.instances = instances;
        this.groups = groups;
        this.roots = roots;
        this.state = state;
        this.nodes = nodes;
    }

    /** Forgets what the node knows, so that it gets a full snapshot next. */
    public void resync(String nodeId) {
        sent.remove(nodeId);
    }

    public void run() {
        lock.lock();
        try {
            var all = instances.findAll();
            var byId = roots.findAll().stream().collect(Collectors.toMap(Root::id, Function.identity()));
            var specs = groups.findAll().stream().collect(Collectors.toMap(GroupSpec::name, Function.identity()));
            var hosting = all.stream().filter(i -> i.state().isActive()).map(Instance::rootId).collect(Collectors.toSet());
            for (var root : byId.values()) {
                var nodeId = root.node().id();
                if (!hosting.contains(root.id()) || !state.connectedNodes().contains(nodeId)) {
                    sent.remove(nodeId);
                    continue;
                }
                var previous = sent.get(nodeId);
                var next = snapshot(previous == null ? 1 : previous.revision() + 1, root, all, byId, specs);
                var message = previous == null ? next : Backends.diff(previous, next);
                if (message != null && nodes.send(nodeId, message)) {
                    sent.put(nodeId, next);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private Backends.Snapshot snapshot(long revision, Root viewer, List<Instance> all, Map<String, Root> roots, Map<String, GroupSpec> specs) {
        var backends = new ArrayList<Backends.Backend>();
        for (var instance : all) {
            if (instance.kind() != InstanceKind.SERVER || instance.state() != InstanceState.RUNNING) {
                continue;
            }
            var host = address(viewer, roots.get(instance.rootId()));
            var group = Optional.ofNullable(specs.get(instance.group()));
            if (host.isPresent()) {
                var stats = state.stats(instance.id());
                backends.add(new Backends.Backend(instance.id(), instance.name(), instance.group(), host.get(), instance.port(),
                    stats.map(s -> s.players()).orElse(0), group.map(g -> g.scaling().maxPlayers()).orElse(100),
                    // Rounded, so that noise does not cause traffic.
                    stats.map(s -> (double) Math.round(s.cpuPercent() / instance.cpuLimit() / 10) * 10).orElse(0.0),
                    InstanceService.isInMaintenance(instance, group), instance.version()));
            }
        }
        var sorted = specs.values().stream().sorted(java.util.Comparator.comparing(GroupSpec::name)).toList();
        var routes = sorted.stream().filter(g -> g.kind() == InstanceKind.SERVER)
            .map(g -> new Backends.GroupRoute(g.name(), g.routing(), g.maintenance(), g.kickAtMaintenance(), g.messages())).toList();
        var proxyGroups = sorted.stream().filter(g -> g.kind() == InstanceKind.PROXY)
            .map(g -> new Backends.ProxyGroup(g.name(), g.proxy(), g.maintenance(), g.kickAtMaintenance(), g.messages())).toList();
        return new Backends.Snapshot(revision, backends, routes, proxies(all, roots, specs), proxyGroups);
    }

    /** Proxies that players can be transferred to when theirs stops. */
    private static List<Backends.Proxy> proxies(List<Instance> all, Map<String, Root> roots, Map<String, GroupSpec> specs) {
        return all.stream().filter(i -> i.kind() == InstanceKind.PROXY && i.state() == InstanceState.RUNNING)
            .filter(i -> !InstanceService.isInMaintenance(i, Optional.ofNullable(specs.get(i.group()))))
            .filter(i -> roots.get(i.rootId()) != null && roots.get(i.rootId()).publicAddress() != null)
            .map(i -> new Backends.Proxy(i.id(), i.name(), i.group(), roots.get(i.rootId()).publicAddress(), i.port()))
            .sorted(java.util.Comparator.comparing(Backends.Proxy::name)).toList();
    }

    /** Best address to reach {@code to} from {@code from}: loopback, then a shared private network, then the public one. */
    public static Optional<String> address(Root from, Root to) {
        if (to == null) {
            return Optional.empty();
        }
        if (from.id().equals(to.id())) {
            return Optional.of("127.0.0.1");
        }
        if (to.privateAddress() != null && to.network() != null && to.network().equalsIgnoreCase(from.network())) {
            return Optional.of(to.privateAddress());
        }
        return Optional.ofNullable(to.publicAddress());
    }
}
