package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A set of files used to provision instances. */
public record TemplateView(String name, TemplateScope scope, String parent, TemplateStorage storage, String description,
                           Integer activeVersion, List<String> exclusions, Map<String, String> variables, List<Version> versions,
                           Instant createdAt) {
    public enum TemplateScope {
        /** Applied to every server and proxy group before its own templates. */
        GLOBAL,
        /** Used by groups that list it. */
        GROUP,
        /** Used by one persistent instance, whose name equals the template name. */
        SERVER
    }

    public enum TemplateStorage {
        /** Versioned archives held by the controller and distributed to nodes. */
        CENTRAL,
        /** A directory in the node's {@code templates} folder that the operator maintains. */
        NODE_LOCAL,
        /** A zip archive on an HTTPS server, pinned by its SHA-256. */
        HTTP
    }

    /**
     * @param source URL for {@link TemplateStorage#HTTP}, otherwise null
     */
    public record Version(int version, String sha256, long sizeBytes, int files, String source, String note, String createdBy, Instant createdAt) {
    }
}
