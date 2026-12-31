package cloud.aether.api.model;

import java.time.Instant;

/** An entry of an instance directory. */
public record FileEntry(String path, boolean directory, long size, Instant modifiedAt) {
}
