package cloud.aether.api.model;

import java.util.List;

/**
 * @param scopes     permissions of the token; they can never exceed those of its owner
 * @param allowedIps addresses or CIDR ranges; empty allows any
 */
public record ApiTokenRequest(String name, List<String> scopes, List<String> allowedIps, Integer expiresInDays) {
}
