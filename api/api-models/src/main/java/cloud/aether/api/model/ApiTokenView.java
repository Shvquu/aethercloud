package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;

/**
 * @param token the secret; only present in the response that creates it
 */
public record ApiTokenView(String id, String name, String owner, List<String> scopes, List<String> allowedIps, Instant createdAt,
                           Instant expiresAt, Instant lastUsedAt, Instant revokedAt, String token) {
    @Override
    public String toString() {
        return "ApiTokenView[id=" + id + ", name=" + name + "]";
    }
}
