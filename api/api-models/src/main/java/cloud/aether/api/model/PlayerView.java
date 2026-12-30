package cloud.aether.api.model;

import java.time.Instant;
import java.util.UUID;

/** An online player. {@code proxy} is null on networks without an AETHER proxy. */
public record PlayerView(UUID uuid, String name, String proxyId, String proxyName, String serverId, String serverName, Instant connectedAt) {
}
