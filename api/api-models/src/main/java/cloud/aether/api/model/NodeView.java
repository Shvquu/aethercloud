package cloud.aether.api.model;

import java.time.Instant;

/** A node agent. */
public record NodeView(String id, String name, String rootId, NodeStatus status, String remoteAddress, String agentVersion, int protocolVersion,
                       ResourceUsage usage, int instances, Instant connectedSince, Instant lastHeartbeat, Instant enrolledAt) {
}
