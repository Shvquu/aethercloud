package cloud.aether.sdk;

import cloud.aether.api.model.PlayerSession;
import cloud.aether.api.model.PlayerView;

import java.util.List;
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

    public CompletableFuture<Void> kick(String player, String reason) {
        return http.run("POST", "/players/" + encode(player) + "/kick", body("reason", reason));
    }
}
