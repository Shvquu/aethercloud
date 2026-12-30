package cloud.aether.api.model;

/** A logical classification such as EU, PROXY-SERVERS or DEVELOPMENT. */
public record RootGroup(String name, String description, int roots) {
}
