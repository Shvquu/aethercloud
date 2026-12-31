package cloud.aether.controller.security;

import cloud.aether.api.model.Permissions;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;

import java.util.List;

/**
 * An authenticated caller.
 *
 * @param sessionId   login session, or null for API tokens
 * @param tokenId     API token, or null for sessions
 * @param permissions effective permissions: for tokens the overlap of the token's scopes and its owner's permissions
 */
public record Principal(String userId, String username, String displayName, List<String> roles, List<String> permissions, String sessionId,
                        String tokenId, String tokenName) {

    public boolean can(String permission) {
        return Permissions.grants(permissions, permission);
    }

    public void require(String permission) {
        if (!can(permission)) {
            throw new AetherException(ErrorCode.FORBIDDEN, "Permission '" + permission + "' is required");
        }
    }

    /** Name shown in the audit log. */
    public String auditName() {
        return tokenName == null ? username : username + " (token " + tokenName + ")";
    }
}
