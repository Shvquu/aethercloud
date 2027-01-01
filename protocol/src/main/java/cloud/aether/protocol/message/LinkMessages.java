package cloud.aether.protocol.message;

import cloud.aether.api.model.PlayerMessage;
import cloud.aether.protocol.Messages.Name;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Messages between a node and the AETHER plugin inside a managed server or proxy, over the loopback interface. */
public final class LinkMessages {
    /** Environment variables the node passes to managed processes. */
    public static final String ENV_ADDRESS = "AETHER_LINK_ADDRESS";
    public static final String ENV_TOKEN_FILE = "AETHER_LINK_TOKEN_FILE";
    public static final String ENV_INSTANCE = "AETHER_INSTANCE_ID";
    /** For programs and scripts in the process that do not speak this protocol, and until the plugin is connected. */
    public static final String ENV_NAME = "AETHER_INSTANCE_NAME";
    public static final String ENV_GROUP = "AETHER_INSTANCE_GROUP";
    public static final String ENV_NODE = "AETHER_NODE";

    private LinkMessages() {
    }

    /**
     * @param token per-instance secret created by the node
     */
    @Name("link.hello")
    public record Hello(String instanceId, String token, int minProtocol, int maxProtocol, String pluginVersion, String platformVersion) {
        @Override
        public String toString() {
            return "Hello[" + instanceId + "]";
        }
    }

    @Name("link.welcome")
    public record Welcome(int protocol, InstanceInfo instance) {
    }

    /** Identity and metadata of the instance the plugin runs in. */
    @Name("link.instance")
    public record InstanceInfo(String instanceId, String name, String group, String node, boolean maintenance, Map<String, String> attributes) {
    }

    /** The server accepts players. */
    @Name("link.ready")
    public record Ready() {
    }

    @Name("link.status")
    public record Status(int players, int maxPlayers, Double tps, Double mspt, long heapUsedMb, long heapMaxMb) {
    }

    /**
     * The server is about to stop. A request: the plugin answers once players are warned and moved away, and the node waits
     * for that a limited time before it stops the process.
     *
     * @param seconds how long the server has to stop once it is told to
     */
    @Name("link.stopping")
    public record StopNotice(String reason, int seconds) {
    }

    /** Runs a line as console command. Used when the node does not own the process's standard input. */
    @Name("link.command")
    public record Command(String command) {
    }

    /** @param group when not null, the proxy chooses a server of this group; one that does not know the field uses {@code server} */
    @Name("link.send-player")
    public record SendPlayer(UUID uuid, String server, String group) {
    }

    @Name("link.kick-player")
    public record KickPlayer(UUID uuid, String reason) {
    }

    /** Shows a message to players who are connected to the instance. Those who are not are left out. */
    @Name("link.show-message")
    public record ShowMessage(List<UUID> players, PlayerMessage message) {
    }

    /** A plugin asks the controller for something, see {@link cloud.aether.protocol.CloudCalls}. Answered with a {@link NodeMessages.CloudResult}. */
    @Name("link.call")
    public record CloudCall(String operation, JsonNode arguments) {
    }

    /** Asks the node for its current view of the network. Answered with a {@link Backends.Snapshot}. */
    @Name("link.servers")
    public record QueryServers() {
    }
}
