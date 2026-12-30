package cloud.aether.protocol.message;

import cloud.aether.protocol.Messages.Name;

import java.util.Map;
import java.util.UUID;

/** Messages between a node and the AETHER plugin inside a managed server or proxy, over the loopback interface. */
public final class LinkMessages {
    /** Environment variables the node passes to managed processes. */
    public static final String ENV_ADDRESS = "AETHER_LINK_ADDRESS";
    public static final String ENV_TOKEN_FILE = "AETHER_LINK_TOKEN_FILE";
    public static final String ENV_INSTANCE = "AETHER_INSTANCE_ID";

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

    /** The server will stop or restart soon; plugins may warn players. */
    @Name("link.stopping")
    public record StopNotice(String reason, int seconds) {
    }

    /** Runs a line as console command. Used when the node does not own the process's standard input. */
    @Name("link.command")
    public record Command(String command) {
    }

    @Name("link.send-player")
    public record SendPlayer(UUID uuid, String server) {
    }

    @Name("link.kick-player")
    public record KickPlayer(UUID uuid, String reason) {
    }

    /** Asks the node for its current view of the network. Answered with a {@link Backends.Snapshot}. */
    @Name("link.servers")
    public record QueryServers() {
    }
}
