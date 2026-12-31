package cloud.aether.proxy.velocity;

import cloud.aether.link.LinkClient;
import cloud.aether.protocol.message.NodeMessages;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.proxy.Player;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Reports players that join, change servers and leave. */
final class PlayerTracker {
    private record Visit(Player player, String server) {
    }

    private final LinkClient link;
    private final Travellers travellers;
    private final Map<UUID, Visit> online = new ConcurrentHashMap<>();

    PlayerTracker(LinkClient link, Travellers travellers) {
        this.link = link;
        this.travellers = travellers;
    }

    @Subscribe(priority = -32_000)
    public void onLogin(PostLoginEvent event) {
        var player = event.getPlayer();
        online.put(player.getUniqueId(), new Visit(player, null));
        link.player(NodeMessages.PlayerEvent.Action.JOIN, player.getUniqueId(), player.getUsername(), null);
    }

    @Subscribe(priority = -32_000)
    public void onServer(ServerConnectedEvent event) {
        var player = event.getPlayer();
        var server = Travellers.name(event.getServer());
        if (online.computeIfPresent(player.getUniqueId(), (id, visit) -> visit.player == player ? new Visit(player, server) : visit) != null) {
            link.player(NodeMessages.PlayerEvent.Action.SWITCH, player.getUniqueId(), player.getUsername(), server);
        }
    }

    @Subscribe(priority = -32_000)
    public void onDisconnect(DisconnectEvent event) {
        var player = event.getPlayer();
        var visit = online.get(player.getUniqueId());
        // The end of a second connection with the same account must not end the first.
        if (visit != null && visit.player == player && online.remove(player.getUniqueId(), visit)) {
            travellers.forget(player.getUniqueId());
            link.player(NodeMessages.PlayerEvent.Action.QUIT, player.getUniqueId(), player.getUsername(), null);
        }
    }

    int count() {
        return online.size();
    }

    List<NodeMessages.PlayerSnapshot.Player> snapshot() {
        return online.entrySet().stream().map(e -> new NodeMessages.PlayerSnapshot.Player(e.getKey(), e.getValue().player.getUsername(), e.getValue().server)).toList();
    }
}
