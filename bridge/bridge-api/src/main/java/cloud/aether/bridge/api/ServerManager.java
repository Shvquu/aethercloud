package cloud.aether.bridge.api;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Knows the servers of the network. Results are snapshots. */
public interface ServerManager {
    /** The server this plugin runs on. */
    CloudServer getCurrentServer();

    /** Name of the group of this server. */
    default String getCurrentGroup() {
        return getCurrentServer().group();
    }

    /** Name of the root and node that runs this server. */
    String getNodeName();

    /**
     * Metadata of this server: the variables of its group. They can be changed while the server runs, see
     * {@link cloud.aether.bridge.api.event.MetadataChangedEvent}.
     */
    Map<String, String> getMetadata();

    /** A running server by name or id. */
    Optional<CloudServer> getServer(String nameOrId);

    /** All running servers. */
    Collection<CloudServer> getServers();

    /** Running servers of a group, ordered by name. */
    List<CloudServer> getServers(String group);

    /** Names of the server groups, including those without a running server. */
    Collection<String> getGroups();
}
