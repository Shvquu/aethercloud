package cloud.aether.cloudflare;

import java.util.regex.Pattern;

/**
 * The comment that proves that a DNS record belongs to this installation. Records without it are never changed or deleted.
 * It stays below the 100 characters that free zones allow.
 *
 * @param cloud  identifier of the installation, so that several can share a zone
 * @param record identifier of the {@link RecordPolicy} the record belongs to
 */
record Marker(String cloud, String record) {
    private static final Pattern FORMAT = Pattern.compile("managed-by:aether cloud=([0-9a-z]+) record=([0-9a-z]+)");

    static Marker parse(String comment) {
        var matcher = FORMAT.matcher(comment == null ? "" : comment.strip());
        return matcher.matches() ? new Marker(matcher.group(1), matcher.group(2)) : null;
    }

    @Override
    public String toString() {
        return "managed-by:aether cloud=" + cloud + " record=" + record;
    }
}
