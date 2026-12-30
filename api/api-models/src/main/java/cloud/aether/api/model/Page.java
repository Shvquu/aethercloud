package cloud.aether.api.model;

import java.util.List;

/**
 * One page of a chronological list, newest first.
 *
 * @param next cursor for the following page, or null at the end
 */
public record Page<T>(List<T> items, String next) {
}
