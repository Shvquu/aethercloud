package cloud.aether.api;

import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.PlayerSession;
import cloud.aether.api.model.PlayerView;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** The players of the whole network. Reading needs {@code players.read}, everything else {@code players.write}. */
public interface PlayerAPI {
    /** Everybody who is online, by name. */
    CompletableFuture<List<PlayerView>> list();

    /** Who is on a server or proxy. */
    CompletableFuture<List<PlayerView>> onServer(String server);

    /** Who is on the servers, or the proxies, of a group. */
    CompletableFuture<List<PlayerView>> inGroup(String group);

    /** An online player. */
    CompletableFuture<Optional<PlayerView>> find(String player);

    default CompletableFuture<Optional<PlayerView>> find(UUID player) {
        return find(player.toString());
    }

    /** Past visits, newest first, also of players who are offline. */
    CompletableFuture<List<PlayerSession>> history(String player, int limit);

    /** Moves a player to a server. Completes when they have arrived. They must be on an AETHER proxy. */
    CompletableFuture<Void> send(String player, String server);

    /** Moves a player to the best server of a group, by the routing strategy of the group. */
    CompletableFuture<Void> sendToGroup(String player, String group);

    /** Disconnects a player from the network. */
    CompletableFuture<Void> kick(String player, String reason);

    /** Shows a message to one player. */
    CompletableFuture<Void> message(String player, PlayerMessage message);

    /** Shows a message to everybody, and returns how many players that are. */
    CompletableFuture<Integer> broadcast(PlayerMessage message);

    /** Shows a message to everybody on a server or proxy. */
    CompletableFuture<Integer> broadcastToServer(String server, PlayerMessage message);

    /** Shows a message to everybody on the servers, or the proxies, of a group. */
    CompletableFuture<Integer> broadcastToGroup(String group, PlayerMessage message);
}
