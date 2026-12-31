package cloud.aether.bridge.api;

import java.util.Objects;

/** Receivers of a message. The sending server itself never gets it. */
public record MessageTarget(String group, String server) {
    private static final MessageTarget ALL = new MessageTarget(null, null);

    /** All servers and proxies. */
    public static MessageTarget all() {
        return ALL;
    }

    /** All servers of a server group or proxies of a proxy group. */
    public static MessageTarget group(String name) {
        return new MessageTarget(Objects.requireNonNull(name), null);
    }

    /** One server or proxy, by name or id. */
    public static MessageTarget server(String nameOrId) {
        return new MessageTarget(null, Objects.requireNonNull(nameOrId));
    }
}
