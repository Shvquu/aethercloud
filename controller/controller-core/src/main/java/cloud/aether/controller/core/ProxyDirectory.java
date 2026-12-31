package cloud.aether.controller.core;

import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceStats;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.ProxyEndpoint;
import cloud.aether.api.model.RootState;
import cloud.aether.common.AetherException;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Decides which proxies should get the next players, for DNS automation, TCP load balancers and transfers between proxies.
 * This is independent of how a proxy chooses a backend server.
 */
public final class ProxyDirectory {
    /** Orders usable proxies, best first. */
    public interface Strategy {
        List<ProxyEndpoint> order(List<ProxyEndpoint> usable, ClientOrigin origin);
    }

    public static final String LEAST_CONNECTIONS = "least-connections";
    private static final double FULL = 100;

    private final GroupService groups;
    private final InstanceRepository instances;
    private final RootRepository roots;
    private final ClusterState state;
    private final Map<String, Strategy> strategies = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> rounds = new ConcurrentHashMap<>();

    ProxyDirectory(GroupService groups, InstanceRepository instances, RootRepository roots, ClusterState state) {
        this.groups = groups;
        this.instances = instances;
        this.roots = roots;
        this.state = state;
        strategies.put(LEAST_CONNECTIONS, sorting(Comparator.comparingInt(ProxyEndpoint::players)));
        // Relative to the capacity, so that proxies of different sizes fill evenly.
        strategies.put("lowest-players", sorting(Comparator.comparingDouble(e -> (double) e.players() / Math.max(1, e.maxPlayers()))));
        strategies.put("priority", sorting(Comparator.comparingInt(ProxyEndpoint::priority).reversed().thenComparingInt(ProxyEndpoint::players)));
        strategies.put("health", sorting(Comparator.comparingDouble(ProxyEndpoint::load)));
        strategies.put("geographic", (usable, origin) -> usable.stream().sorted(Comparator.comparingDouble((ProxyEndpoint e) -> distance(e, origin))
            .thenComparingInt(ProxyEndpoint::players)).toList());
        strategies.put("round-robin", (usable, origin) -> {
            var order = new ArrayList<>(usable);
            if (!order.isEmpty()) {
                Collections.rotate(order, -Math.floorMod(rounds.computeIfAbsent(order.getFirst().group(), g -> new AtomicInteger()).getAndIncrement(), order.size()));
            }
            return order;
        });
    }

    private static Strategy sorting(Comparator<ProxyEndpoint> comparator) {
        return (usable, origin) -> usable.stream().sorted(comparator).toList();
    }

    /** Adds a strategy under a new name. Closing the result removes it. */
    public AutoCloseable register(String name, Strategy strategy) {
        if (strategies.putIfAbsent(name, strategy) != null) {
            throw AetherException.conflict("A proxy strategy named '" + name + "' exists already");
        }
        return () -> strategies.remove(name, strategy);
    }

    /**
     * Proxies of the group that can take players, best first. If there is none, the fallback groups are tried in order.
     *
     * @param strategy overrides the strategy of the group; may be null
     */
    public List<ProxyEndpoint> endpoints(String groupName, String strategy, ClientOrigin origin) {
        var group = groups.get(InstanceKind.PROXY, groupName);
        var name = strategy != null ? strategy : group.routing().strategy();
        var chosen = strategies.get(name);
        if (chosen == null) {
            throw AetherException.invalid("There is no proxy strategy '" + name + "'; available are " + String.join(", ", new TreeSet<>(strategies.keySet())));
        }
        var tried = new HashSet<String>();
        var queue = new ArrayList<>(List.of(group.name()));
        queue.addAll(group.routing().fallbackGroups());
        for (var candidate : queue) {
            if (!tried.add(candidate)) {
                continue;
            }
            var usable = usable(candidate);
            if (!usable.isEmpty()) {
                return chosen.order(usable, origin == null ? ClientOrigin.UNKNOWN : origin);
            }
        }
        return List.of();
    }

    private List<ProxyEndpoint> usable(String groupName) {
        var group = groups.list(InstanceKind.PROXY).stream().filter(g -> g.name().equals(groupName)).findFirst();
        if (group.isEmpty() || group.get().maintenance()) {
            return List.of();
        }
        return available(group.get());
    }

    private List<ProxyEndpoint> available(GroupSpec group) {
        var byId = roots.findAll().stream().collect(Collectors.toMap(Root::id, Function.identity()));
        return instances.findByGroup(group.name()).stream()
            .filter(i -> i.state() == InstanceState.RUNNING && !InstanceService.isInMaintenance(i, java.util.Optional.of(group)))
            .filter(i -> i.rootId() != null && byId.containsKey(i.rootId()))
            .filter(i -> {
                var root = byId.get(i.rootId());
                return root.publicAddress() != null && state.status(root) == NodeStatus.ONLINE && root.state() != RootState.DRAINING && root.state() != RootState.DISABLED;
            })
            .map(i -> endpoint(i, byId.get(i.rootId()), group)).filter(e -> e.players() < e.maxPlayers())
            .sorted(Comparator.comparing(ProxyEndpoint::name)).toList();
    }

    private ProxyEndpoint endpoint(Instance instance, Root root, GroupSpec group) {
        var stats = state.stats(instance.id());
        int players = stats.map(InstanceStats::players).orElse(0);
        int max = stats.map(InstanceStats::maxPlayers).filter(m -> m > 0).orElse(group.scaling().maxPlayers());
        double cpu = stats.map(s -> s.cpuPercent() / instance.cpuLimit()).orElse(0.0);
        double heap = stats.filter(s -> s.heapMaxMb() > 0).map(s -> FULL * s.heapUsedMb() / s.heapMaxMb()).orElse(0.0);
        double load = Math.min(FULL, Math.max(FULL * players / max, Math.max(cpu, heap)));
        return new ProxyEndpoint(instance.id(), instance.name(), instance.group(), root.name(), root.region(), root.latitude(), root.longitude(), root.priority(),
            root.publicAddress(), instance.port(), players, max, Math.round(load * 10) / 10.0);
    }

    /** Kilometers where both positions are known; otherwise the same region is near and everything else far. */
    private static double distance(ProxyEndpoint endpoint, ClientOrigin origin) {
        if (origin.latitude() != null && origin.longitude() != null && endpoint.latitude() != null && endpoint.longitude() != null) {
            double from = Math.toRadians(origin.latitude());
            double to = Math.toRadians(endpoint.latitude());
            double lat = Math.sin((to - from) / 2);
            double lon = Math.sin(Math.toRadians(endpoint.longitude() - origin.longitude()) / 2);
            return 2 * 6371 * Math.asin(Math.min(1, Math.sqrt(lat * lat + Math.cos(from) * Math.cos(to) * lon * lon)));
        }
        return origin.region() != null && origin.region().equalsIgnoreCase(endpoint.region()) ? 0 : 20_000;
    }
}
