package cloud.aether.api.model;

/**
 * A proxy that can take new connections, as seen by whatever distributes players between the proxies.
 *
 * @param address public address of the root
 * @param load    0 is idle and 100 busy: the highest of processor, heap and player usage
 */
public record ProxyEndpoint(String instanceId, String name, String group, String root, String region, Double latitude, Double longitude, int priority,
                            String address, int port, int players, int maxPlayers, double load) {
}
