package cloud.aether.api.model;

import java.util.List;

/**
 * How proxies route players into and out of a server group.
 *
 * @param strategy       built-in strategy name or the id of a custom routing provider
 * @param initial        players joining the network may be sent to this group
 * @param priority       higher values are tried first among initial and fallback groups
 * @param fallbackGroups groups tried in order when an instance of this group is lost
 */
public record RoutingSpec(String strategy, boolean initial, int priority, List<String> fallbackGroups) {
    public static final String LOWEST_PLAYERS = "lowest-players";
    public static final String LEAST_LOADED = "least-loaded";
    public static final String ROUND_ROBIN = "round-robin";
    public static final String PRIORITY = "priority";

    public RoutingSpec {
        strategy = strategy == null || strategy.isBlank() ? LOWEST_PLAYERS : strategy;
        fallbackGroups = fallbackGroups == null ? List.of() : List.copyOf(fallbackGroups);
    }

    public static RoutingSpec defaults() {
        return new RoutingSpec(null, false, 0, null);
    }
}
