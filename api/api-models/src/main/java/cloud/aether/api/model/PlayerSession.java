package cloud.aether.api.model;

import java.time.Instant;
import java.util.UUID;

/** A past or current visit of a player. */
public record PlayerSession(UUID uuid, String name, String proxyName, String lastServer, Instant connectedAt, Instant disconnectedAt) {
}
