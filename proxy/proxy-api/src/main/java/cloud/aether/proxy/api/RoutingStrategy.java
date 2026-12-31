package cloud.aether.proxy.api;

import java.util.List;
import java.util.UUID;

/** Decides which server of a group a player is sent to. Groups choose one by name as {@code routing.strategy}. */
@FunctionalInterface
public interface RoutingStrategy {
    /**
     * @param player   who is sent
     * @param group    group the servers belong to
     * @param previous name of the server the player is on or has just lost; null when joining
     */
    record Request(UUID player, String playerName, String group, String previous) {
    }

    /**
     * Orders the servers, best first. Must be quick, because the player is waiting.
     *
     * @param candidates servers that can take the player: running, reachable, not full and not in maintenance; never empty
     * @return candidates in the order they should be tried. Servers can be left out; none at all means the next group is tried.
     */
    List<BackendServer> order(List<BackendServer> candidates, Request request);
}
