package cloud.aether.bridge.api;

/**
 * Entry point for plugins on a Minecraft server that belongs to an AETHER network.
 *
 * <pre>{@code
 * CloudServer server = AetherAPI.getInstance().getServerManager().getCurrentServer();
 * }</pre>
 *
 * Every method of the API can be called from any thread, and none waits for the network: information about other servers
 * comes from a local copy that the node keeps up to date, and actions return a future.
 */
public interface AetherAPI {
    /**
     * @throws IllegalStateException when the server was not started by AETHER or AETHER-Bridge is not enabled (yet).
     *                               Plugins should declare {@code depend: [AETHER-Bridge]} or check {@link #isAvailable()}.
     */
    static AetherAPI getInstance() {
        var instance = AetherProvider.current();
        if (instance == null) {
            throw new IllegalStateException("AETHER is not available: AETHER-Bridge is not enabled, or this server was not started by an AETHER node");
        }
        return instance;
    }

    static boolean isAvailable() {
        return AetherProvider.current() != null;
    }

    /** This server and the others of the network. */
    ServerManager getServerManager();

    /** Players on this server and moving them through the network. */
    PlayerManager getPlayerManager();

    /** Connection to the cloud and messages between servers. */
    CloudManager getCloudManager();

    /** Notifications about the network. */
    EventManager getEventManager();

    /** Services that plugins on this server offer to each other. */
    ServiceManager getServiceManager();
}
