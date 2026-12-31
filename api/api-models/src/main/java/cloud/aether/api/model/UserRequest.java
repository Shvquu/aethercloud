package cloud.aether.api.model;

import java.util.List;

/** Creates or updates an account; null fields are left unchanged on update. */
public record UserRequest(String username, String displayName, String password, List<String> roles, Boolean enabled) {
    @Override
    public String toString() {
        return "UserRequest[username=" + username + ", roles=" + roles + "]";
    }
}
