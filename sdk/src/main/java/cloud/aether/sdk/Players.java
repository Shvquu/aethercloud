package cloud.aether.sdk;

import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.PlayerSession;
import cloud.aether.api.model.PlayerView;
import cloud.aether.common.util.Json;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.body;
import static cloud.aether.sdk.Transport.encode;
import static cloud.aether.sdk.Transport.query;

/** Players of the network. A UUID or the name of an online player identifies one. */
public final class Players {
    private final Transport http;

    Players(Transport http) {
        this.http = http;
    }

    public CompletableFuture<List<PlayerView>> list() {
        return http.list("/players", PlayerView.class);
    }

    public CompletableFuture<PlayerView> get(String player) {
        return http.get("/players/" + encode(player), PlayerView.class);
    }

    public CompletableFuture<List<PlayerSession>> history(String player, int limit) {
        return http.list("/players/" + encode(player) + "/history" + query("limit", limit), PlayerSession.class);
    }

    public CompletableFuture<Void> send(String player, String server) {
        return http.run("POST", "/players/" + encode(player) + "/send", body("server", server));
    }

    /** Moves a player to the best server of a group, by the routing strategy of the group. */
    public CompletableFuture<Void> sendToGroup(String player, String group) {
        return http.run("POST", "/players/" + encode(player) + "/send", body("group", group));
    }

    /** Shows a message in the chat, above the hotbar or as title. */
    public CompletableFuture<Void> message(String player, PlayerMessage message) {
        return http.run("POST", "/players/" + encode(player) + "/message", message);
    }

    /** Shows a message to everybody, and returns how many players that are. */
    public CompletableFuture<Integer> broadcast(PlayerMessage message) {
        return broadcast(message, null, null);
    }

    public CompletableFuture<Integer> broadcastToServer(String server, PlayerMessage message) {
        return broadcast(message, "server", Objects.requireNonNull(server, "server"));
    }

    public CompletableFuture<Integer> broadcastToGroup(String group, PlayerMessage message) {
        return broadcast(message, "group", Objects.requireNonNull(group, "group"));
    }

    private CompletableFuture<Integer> broadcast(PlayerMessage message, String key, String value) {
        var body = Json.mapper().createObjectNode();
        body.set("message", Json.tree(message));
        if (key != null) {
            body.put(key, value);
        }
        return http.send("POST", "/players/broadcast", body, JsonNode.class).thenApply(result -> result.path("players").asInt(0));
    }

    public CompletableFuture<Void> kick(String player, String reason) {
        return http.run("POST", "/players/" + encode(player) + "/kick", body("reason", reason));
    }
}
