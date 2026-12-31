package cloud.aether.proxy.api;

/**
 * A running server behind the proxy at one moment.
 *
 * @param id      stable identifier
 * @param name    name within the network, under which the server is registered on the proxy
 * @param players players on the server, including those this proxy has just sent there
 * @param load    processor use in percent of what the server may use
 */
public record BackendServer(String id, String name, String group, int players, int maxPlayers, double load, boolean maintenance, String minecraftVersion) {
    public boolean isFull() {
        return players >= maxPlayers;
    }
}
