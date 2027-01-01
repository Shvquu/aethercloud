package cloud.aether.proxy.velocity;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/** Makes players leave when maintenance begins: servers for their fallback groups, proxies for good. */
final class Maintenance {
    private final ProxyServer proxy;
    private final Router router;
    private final Travellers travellers;
    private final Settings settings;
    private final RoutingListener routing;
    private final BiFunction<Player, RegisteredServer, CompletableFuture<Boolean>> connect;
    private final Set<UUID> leaving = ConcurrentHashMap.newKeySet();

    Maintenance(ProxyServer proxy, Router router, Travellers travellers, Settings settings, RoutingListener routing,
                BiFunction<Player, RegisteredServer, CompletableFuture<Boolean>> connect) {
        this.proxy = proxy;
        this.router = router;
        this.travellers = travellers;
        this.settings = settings;
        this.routing = routing;
        this.connect = connect;
    }

    /** Called whenever the network changes and every second, so that a player whose move failed gets another chance. */
    void enforce() {
        boolean everywhere = settings.mustLeaveProxy();
        if (!everywhere && !router.mustLeaveAnywhere()) {
            return;
        }
        for (var player : proxy.getAllPlayers()) {
            if (player.hasPermission(Travellers.BYPASS)) {
                continue;
            }
            if (everywhere) {
                player.disconnect(settings.text("message.maintenance"));
                continue;
            }
            var server = Travellers.currentServer(player);
            if (server != null && router.mustLeave(server)) {
                leave(player, server);
            }
        }
    }

    private void leave(Player player, String server) {
        if (!leaving.add(player.getUniqueId())) {
            return;
        }
        var text = routing.maintenance(server);
        var target = router.fallback(server, travellers.of(player)).flatMap(routing::registered);
        if (target.isEmpty()) {
            leaving.remove(player.getUniqueId());
            player.disconnect(text);
            return;
        }
        connect.apply(player, target.get()).whenComplete((ok, e) -> {
            leaving.remove(player.getUniqueId());
            if (Boolean.TRUE.equals(ok)) {
                player.sendMessage(text);
            }
        });
    }
}
