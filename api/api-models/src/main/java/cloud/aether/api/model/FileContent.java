package cloud.aether.api.model;

/**
 * A text file of an instance.
 *
 * @param sha256 digest of the content that was read; sending it back on write detects concurrent edits
 */
public record FileContent(String path, String content, String sha256) {
}
