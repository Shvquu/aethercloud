package cloud.aether.api.model;

/** Where a connection comes from, as far as known. Every field may be null. */
public record ClientOrigin(String region, Double latitude, Double longitude) {
    public static final ClientOrigin UNKNOWN = new ClientOrigin(null, null, null);
}
