package cloud.aether.proxy.velocity;

import cloud.aether.api.model.RoutingSpec;
import cloud.aether.proxy.api.BackendServer;
import cloud.aether.proxy.api.RoutingStrategy;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Strategies by name: the built-in ones and those of other plugins. */
final class Strategies {
    /** Lobby-2 before Lobby-10. */
    static final Comparator<BackendServer> BY_NAME = Comparator.<BackendServer>comparingInt(s -> s.name().length()).thenComparing(BackendServer::name);

    private final Logger log;
    private final Map<String, RoutingStrategy> strategies = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> rounds = new ConcurrentHashMap<>();
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    Strategies(Logger log) {
        this.log = log;
        strategies.put(RoutingSpec.LOWEST_PLAYERS, (servers, r) -> sorted(servers, Comparator.comparingInt(BackendServer::players)));
        strategies.put(RoutingSpec.LEAST_LOADED, (servers, r) -> sorted(servers, Comparator.comparingDouble(BackendServer::load)
            .thenComparingInt(BackendServer::players)));
        // Fills one server after the other, so that the last ones empty and can be stopped.
        strategies.put(RoutingSpec.PRIORITY, (servers, r) -> sorted(servers, BY_NAME));
        strategies.put(RoutingSpec.ROUND_ROBIN, (servers, r) -> {
            var order = new ArrayList<>(sorted(servers, BY_NAME));
            int turn = rounds.computeIfAbsent(r.group(), g -> new AtomicInteger()).getAndIncrement();
            Collections.rotate(order, -Math.floorMod(turn, order.size()));
            return order;
        });
    }

    private static List<BackendServer> sorted(List<BackendServer> servers, Comparator<BackendServer> comparator) {
        return servers.stream().sorted(comparator.thenComparing(BY_NAME)).toList();
    }

    void register(String name, RoutingStrategy strategy) {
        if (strategies.putIfAbsent(name, strategy) != null) {
            throw new IllegalStateException("A routing strategy named '" + name + "' exists already");
        }
        reported.remove(name);
    }

    void unregister(String name) {
        if (List.of(RoutingSpec.LOWEST_PLAYERS, RoutingSpec.LEAST_LOADED, RoutingSpec.PRIORITY, RoutingSpec.ROUND_ROBIN).contains(name)) {
            throw new IllegalArgumentException("'" + name + "' is built in");
        }
        strategies.remove(name);
    }

    /** Never fails: players must not be stuck because a strategy is missing or broken. */
    List<BackendServer> order(String name, List<BackendServer> candidates, RoutingStrategy.Request request) {
        var strategy = strategies.get(name);
        if (strategy == null) {
            if (reported.add(name)) {
                log.warn("No plugin offers the routing strategy '{}' of group {}; using {}", name, request.group(), RoutingSpec.LOWEST_PLAYERS);
            }
            strategy = strategies.get(RoutingSpec.LOWEST_PLAYERS);
        }
        try {
            var allowed = new ArrayList<>(strategy.order(List.copyOf(candidates), request));
            allowed.retainAll(candidates);
            return allowed;
        } catch (Exception | LinkageError e) {
            log.error("Routing strategy '{}' failed; using {}", name, RoutingSpec.LOWEST_PLAYERS, e);
            return strategies.get(RoutingSpec.LOWEST_PLAYERS).order(candidates, request);
        }
    }
}
