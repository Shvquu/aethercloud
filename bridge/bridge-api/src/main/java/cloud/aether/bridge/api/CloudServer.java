package cloud.aether.bridge.api;

/**
 * State of a server in the network at one moment.
 *
 * @param id          stable identifier
 * @param name        name within the network, such as {@code Lobby-1}; also its name on the proxies
 * @param load        processor use in percent of what the server may use
 * @param maintenance only players with permission can join
 */
public record CloudServer(String id, String name, String group, int players, int maxPlayers, double load, boolean maintenance, String minecraftVersion) {
    public boolean isFull() {
        return players >= maxPlayers;
    }
}
