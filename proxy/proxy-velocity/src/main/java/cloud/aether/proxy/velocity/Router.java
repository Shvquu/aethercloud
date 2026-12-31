package cloud.aether.proxy.velocity;

import cloud.aether.api.model.RoutingSpec;
import cloud.aether.protocol.message.Backends;
import cloud.aether.proxy.api.BackendServer;
import cloud.aether.proxy.api.RoutingStrategy;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Knows the servers and groups and decides where players go. Independent of the proxy software. */
final class Router {
    /** Player counts of servers arrive every few seconds. Until then those who were just sent there are added. */
    private static final long ASSIGNMENT_COUNTS = Duration.ofSeconds(5).toNanos();
    private static final int REMEMBERED = 500;

    /** Who is routed and which servers are out of the question. */
    record Traveller(java.util.UUID uuid, String name, String previous, boolean bypassMaintenance, Set<String> excluded) {
    }

    private record State(Map<String, Backends.Backend> byName, Map<String, Backends.GroupRoute> groups) {
    }

    private final Strategies strategies;
    private final LongSupplier clock;
    private volatile State state = new State(Map.of(), Map.of());
    private final Map<String, ArrayDeque<Long>> assignments = new ConcurrentHashMap<>();
    /** Servers this proxy cannot reach although they run, or which said that they are about to stop. */
    private final Set<String> unavailable = ConcurrentHashMap.newKeySet();
    /** Groups of servers that existed, to find the fallback for their players. */
    private final Map<String, String> groupsOfServers = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > REMEMBERED;
        }
    });

    Router(Strategies strategies, LongSupplier clock) {
        this.strategies = strategies;
        this.clock = clock;
    }

    void apply(Backends.Snapshot snapshot) {
        var byName = new LinkedHashMap<String, Backends.Backend>();
        var ids = new java.util.HashSet<String>();
        snapshot.backends().forEach(b -> {
            byName.put(b.name(), b);
            ids.add(b.name());
            groupsOfServers.put(b.name(), b.group());
        });
        var groups = new LinkedHashMap<String, Backends.GroupRoute>();
        snapshot.groups().forEach(g -> groups.put(g.group(), g));
        state = new State(byName, groups);
        // A server that was gone and is back starts with a clean record.
        unavailable.retainAll(ids);
        assignments.keySet().retainAll(ids);
    }

    /** Notes that a player is on the way, so that the next one sees the server fuller. */
    void assigned(String server) {
        var times = assignments.computeIfAbsent(server, s -> new ArrayDeque<>());
        synchronized (times) {
            times.add(clock.getAsLong());
        }
    }

    private int underway(String server) {
        var times = assignments.get(server);
        if (times == null) {
            return 0;
        }
        synchronized (times) {
            while (!times.isEmpty() && clock.getAsLong() - times.peek() > ASSIGNMENT_COUNTS) {
                times.poll();
            }
            return times.size();
        }
    }

    /** @return whether this is news */
    boolean markUnavailable(String server) {
        return state.byName.containsKey(server) && unavailable.add(server);
    }

    void markAvailable(String server) {
        unavailable.remove(server);
    }

    boolean isAvailable(String server) {
        return state.byName.containsKey(server) && !unavailable.contains(server);
    }

    Set<String> unavailable() {
        return Set.copyOf(unavailable);
    }

    private BackendServer view(Backends.Backend b) {
        return new BackendServer(b.instanceId(), b.name(), b.group(), b.players() + underway(b.name()), b.maxPlayers(), b.load(), b.maintenance(), b.minecraftVersion());
    }

    Collection<BackendServer> servers() {
        return state.byName.values().stream().map(this::view).toList();
    }

    List<BackendServer> servers(String group) {
        return state.byName.values().stream().filter(b -> b.group().equalsIgnoreCase(group)).map(this::view).sorted(Strategies.BY_NAME).toList();
    }

    Optional<BackendServer> server(String nameOrId) {
        return state.byName.values().stream().filter(b -> b.name().equalsIgnoreCase(nameOrId) || b.instanceId().equals(nameOrId)).findFirst().map(this::view);
    }

    Optional<String> group(String name) {
        return state.groups.keySet().stream().filter(g -> g.equalsIgnoreCase(name)).findFirst();
    }

    int playersOnServers() {
        return state.byName.values().stream().mapToInt(Backends.Backend::players).sum();
    }

    /** Groups for joining players, best first. */
    List<String> initialGroups() {
        return state.groups.values().stream().filter(g -> g.routing().initial())
            .sorted(Comparator.<Backends.GroupRoute>comparingInt(g -> -g.routing().priority()).thenComparing(Backends.GroupRoute::group))
            .map(Backends.GroupRoute::group).toList();
    }

    boolean isInitial(String server) {
        var group = groupsOfServers.get(server);
        return group != null && initialGroups().contains(group);
    }

    Optional<BackendServer> toGroup(String group, Traveller traveller) {
        var route = state.groups.get(group);
        var routing = route == null ? RoutingSpec.defaults() : route.routing();
        if (route != null && route.maintenance() && !traveller.bypassMaintenance()) {
            return Optional.empty();
        }
        var candidates = servers(group).stream().filter(s -> !s.isFull() && !unavailable.contains(s.name()) && !traveller.excluded().contains(s.name()))
            .filter(s -> !s.maintenance() || traveller.bypassMaintenance()).toList();
        // Those who may enter servers in maintenance are still not sent there while others exist.
        var open = candidates.stream().filter(s -> !s.maintenance()).toList();
        var usable = open.isEmpty() ? candidates : open;
        return usable.isEmpty() ? Optional.empty()
            : strategies.order(routing.strategy(), usable, new RoutingStrategy.Request(traveller.uuid(), traveller.name(), group, traveller.previous())).stream().findFirst();
    }

    private Optional<BackendServer> toFirst(Collection<String> groups, Traveller traveller) {
        return groups.stream().map(g -> toGroup(g, traveller)).flatMap(Optional::stream).findFirst();
    }

    Optional<BackendServer> initial(Traveller traveller) {
        return toFirst(initialGroups(), traveller);
    }

    /** Where a player goes when {@code lost} is no longer an option: the fallback groups of its group, then the initial groups. */
    Optional<BackendServer> fallback(String lost, Traveller traveller) {
        var order = new LinkedHashSet<String>();
        var group = Optional.ofNullable(groupsOfServers.get(lost)).map(state.groups::get);
        group.ifPresent(g -> order.addAll(g.routing().fallbackGroups()));
        order.addAll(initialGroups());
        var excluded = new java.util.HashSet<>(traveller.excluded());
        excluded.add(lost);
        return toFirst(new ArrayList<>(order), new Traveller(traveller.uuid(), traveller.name(), lost, traveller.bypassMaintenance(), excluded));
    }

    boolean isInMaintenance(String server) {
        var backend = state.byName.get(server);
        var route = backend == null ? null : state.groups.get(backend.group());
        return backend != null && (backend.maintenance() || route != null && route.maintenance());
    }

    private Optional<Backends.GroupRoute> routeOf(String server) {
        return Optional.ofNullable(groupsOfServers.get(server)).map(state.groups::get);
    }

    /** Whether players have to leave this server because its group is in maintenance. */
    boolean mustLeave(String server) {
        return state.byName.containsKey(server) && routeOf(server).filter(Router::mustLeave).isPresent();
    }

    boolean mustLeaveAnywhere() {
        return state.groups.values().stream().anyMatch(Router::mustLeave);
    }

    private static boolean mustLeave(Backends.GroupRoute group) {
        return group.maintenance() && group.kickAtMaintenance();
    }

    /** Text that the group of a server has for its players, also when that server is gone. */
    Optional<String> message(String server, String name) {
        return routeOf(server).map(g -> g.messages().get(name));
    }

    /** The same for a group. */
    Optional<String> groupMessage(String group, String name) {
        return Optional.ofNullable(state.groups.get(group)).map(g -> g.messages().get(name));
    }

    boolean isGroupInMaintenance(String group) {
        var route = state.groups.get(group);
        return route != null && route.maintenance();
    }

    boolean isKnown(String server) {
        return state.byName.containsKey(server);
    }
}
