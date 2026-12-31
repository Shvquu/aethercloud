package cloud.aether.proxy.api;

import cloud.aether.api.GroupAPI;
import cloud.aether.api.PlayerAPI;
import cloud.aether.api.ServerAPI;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Entry point for plugins on a Velocity proxy that belongs to an AETHER network. All methods can be called from any thread
 * and none blocks. Plugins should declare a dependency on {@code aether-proxy}.
 */
public interface AetherProxyAPI {
    /** @throws IllegalStateException when the proxy was not started by AETHER or AETHER-Proxy is not ready yet */
    static AetherProxyAPI getInstance() {
        var instance = Provider.CURRENT.get();
        if (instance == null) {
            throw new IllegalStateException("AETHER is not available: AETHER-Proxy is not ready, or this proxy was not started by an AETHER node");
        }
        return instance;
    }

    /** Name of this proxy, such as {@code Proxy-1}. */
    String getName();

    /** Proxy group this proxy belongs to. */
    String getGroup();

    /** Whether the node agent is reachable. While it is not, the proxy keeps working with what it knows. */
    boolean isConnected();

    /** All running servers of the network. */
    Collection<BackendServer> getServers();

    /** Running servers of a group, ordered by name. */
    List<BackendServer> getServers(String group);

    Optional<BackendServer> getServer(String nameOrId);

    /**
     * Offers a way to choose servers.
     *
     * @throws IllegalStateException when the name is taken
     */
    void registerStrategy(String name, RoutingStrategy strategy);

    void unregisterStrategy(String name);

    /** Chooses a server as if the player were to be sent to the group now. */
    Optional<BackendServer> route(UUID player, String group);

    /** Sends a player of this proxy to the best server of a group. The result tells whether they arrived. */
    CompletableFuture<Boolean> connectToGroup(UUID player, String group);

    /** All players of the network: find, move, disconnect them and show them messages. */
    default PlayerAPI getPlayerAPI() {
        throw new UnsupportedOperationException("This implementation has no PlayerAPI");
    }

    /** All servers and proxies, also those that do not run: create, start, stop and change them. */
    default ServerAPI getServerAPI() {
        throw new UnsupportedOperationException("This implementation has no ServerAPI");
    }

    /** All groups with every setting. */
    default GroupAPI getGroupAPI() {
        throw new UnsupportedOperationException("This implementation has no GroupAPI");
    }

    /** For AETHER-Proxy, and for tests of plugins that use the API. */
    final class Provider {
        private static final AtomicReference<AetherProxyAPI> CURRENT = new AtomicReference<>();

        private Provider() {
        }

        /** @param api null when the plugin stops */
        public static void set(AetherProxyAPI api) {
            CURRENT.set(api);
        }
    }
}
