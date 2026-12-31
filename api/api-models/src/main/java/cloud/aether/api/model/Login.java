package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;

/** Request and response types of the authentication endpoints. */
public final class Login {
    private Login() {
    }

    public record Request(String username, String password) {
        @Override
        public String toString() {
            return "Login.Request[username=" + username + "]";
        }
    }

    public record ChangePassword(String currentPassword, String newPassword) {
        @Override
        public String toString() {
            return "Login.ChangePassword[]";
        }
    }

    /**
     * @param token session token for non-browser clients; browsers receive it as an HttpOnly cookie instead
     */
    public record Response(String token, Instant expiresAt, Identity identity) {
        @Override
        public String toString() {
            return "Login.Response[identity=" + identity + "]";
        }
    }

    public record Identity(String userId, String username, String displayName, List<String> roles, List<String> permissions, String tokenName) {
    }

    public record Session(String id, String userAgent, String ip, Instant createdAt, Instant lastSeenAt, Instant expiresAt, boolean current) {
    }
}
