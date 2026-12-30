package cloud.aether.api.model;

import java.time.Instant;

/**
 * One-time credentials for installing a node agent.
 *
 * @param token shown once; it also pins the controller's TLS identity
 */
public record Enrollment(String rootId, String nodeId, String token, Instant expiresAt, String command) {
}
