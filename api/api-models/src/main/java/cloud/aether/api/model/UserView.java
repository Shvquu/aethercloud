package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;

public record UserView(String id, String username, String displayName, List<String> roles, boolean enabled, Instant createdAt, Instant lastLoginAt) {
}
