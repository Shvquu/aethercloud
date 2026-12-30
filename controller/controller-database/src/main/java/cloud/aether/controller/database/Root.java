package cloud.aether.controller.database;

import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootState;

import java.time.Instant;
import java.util.List;

/** A registered root server and the identity of its node agent. */
public record Root(String id, String name, String description, String hostname, String publicAddress, String privateAddress, String network,
                   String region, Double latitude, Double longitude, List<String> tags, List<String> groups, int priority, RootState state,
                   RootLimits limits, HardwareInfo hardware, Instant createdAt, Node node) {
    /**
     * @param publicKey base64 Ed25519 key, or null before enrollment
     */
    public record Node(String id, String publicKey, String agentVersion, int protocolVersion, Instant enrolledAt, Instant lastHeartbeat) {
    }
}
