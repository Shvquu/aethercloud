package cloud.aether.cloudflare;

import java.time.Instant;

/**
 * A Cloudflare API token under a name of the administrator's choice.
 *
 * @param token encrypted with the controller's master key
 */
record Account(String id, String name, String token, Instant createdAt) {
}
