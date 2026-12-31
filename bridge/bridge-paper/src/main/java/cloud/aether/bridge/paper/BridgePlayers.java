package cloud.aether.bridge.paper;

import cloud.aether.bridge.api.CloudServer;
import cloud.aether.bridge.api.PlayerManager;
import cloud.aether.link.LinkClient;
import cloud.aether.link.PlayerChannel;
import cloud.aether.protocol.message.NodeMessages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Tracks the players of this server without touching the main thread's data from other threads. */
final class BridgePlayers implements PlayerManager, Listener {
    private final Plugin plugin;
    private final LinkClient link;
    private final BridgeServers servers;
    private final Map<UUID, Player> online = new ConcurrentHashMap<>();

    BridgePlayers(Plugin plugin, LinkClient link, BridgeServers servers) {
        this.plugin = plugin;
        this.link = link;
        this.servers = servers;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        online.put(player.getUniqueId(), player);
        link.player(NodeMessages.PlayerEvent.Action.JOIN, player.getUniqueId(), player.getName(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        if (online.remove(player.getUniqueId(), player)) {
            link.player(NodeMessages.PlayerEvent.Action.QUIT, player.getUniqueId(), player.getName(), null);
        }
    }

    int count() {
        return online.size();
    }

    Collection<Player> online() {
        return online.values();
    }

    List<NodeMessages.PlayerSnapshot.Player> snapshot() {
        return online.values().stream().map(p -> new NodeMessages.PlayerSnapshot.Player(p.getUniqueId(), p.getName(), null)).toList();
    }

    Player get(UUID uuid) {
        return online.get(uuid);
    }

    @Override
    public Collection<UUID> getLocalPlayers() {
        return Set.copyOf(online.keySet());
    }

    @Override
    public int getNetworkPlayerCount() {
        return servers.getServers().stream().mapToInt(CloudServer::players).sum();
    }

    @Override
    public int getPlayerCount(String group) {
        return servers.getServers(group).stream().mapToInt(CloudServer::players).sum();
    }

    @Override
    public boolean connect(UUID player, String server) {
        return servers.getServer(server).map(target -> request(player, new PlayerChannel(PlayerChannel.Action.SERVER, target.name()))).orElse(false);
    }

    @Override
    public boolean connectToGroup(UUID player, String group) {
        return !servers.getServers(group).isEmpty() && request(player, new PlayerChannel(PlayerChannel.Action.GROUP, group));
    }

    boolean request(UUID uuid, PlayerChannel request) {
        var player = online.get(uuid);
        // Proxies announce the channel for each player they connect.
        if (player == null || !player.getListeningPluginChannels().contains(PlayerChannel.ID) || !plugin.isEnabled()) {
            return false;
        }
        if (Bukkit.isPrimaryThread()) {
            player.sendPluginMessage(plugin, PlayerChannel.ID, request.encode());
            return true;
        }
        return player.getScheduler().execute(plugin, () -> player.sendPluginMessage(plugin, PlayerChannel.ID, request.encode()), null, 1);
    }
}
