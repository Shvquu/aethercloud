package cloud.aether.bridge.api;

import java.util.Collection;
import java.util.UUID;

/** Players on this server and in the network. */
public interface PlayerManager {
    /** Players on this server. */
    Collection<UUID> getLocalPlayers();

    /** Number of players on all running servers. */
    int getNetworkPlayerCount();

    /** Number of players on the running servers of a group. */
    int getPlayerCount(String group);

    /**
     * Asks the player's proxy to move them to a server. The player leaves this server when that succeeds and sees a message
     * when it does not.
     *
     * @return false when the player is not on this server, did not come through an AETHER proxy, or the server is not running
     */
    boolean connect(UUID player, String server);

    /** Asks the player's proxy to move them to the best server of a group, by the routing strategy of the group. */
    boolean connectToGroup(UUID player, String group);
}
