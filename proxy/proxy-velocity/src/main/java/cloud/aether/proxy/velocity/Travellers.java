package cloud.aether.proxy.velocity;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Remembers for a moment which servers a player was just thrown out of, so that nobody is sent in circles. */
final class Travellers {
    static final String BYPASS = "aether.maintenance.bypass";
    private static final long FORGET = Duration.ofSeconds(30).toNanos();

    private final LongSupplier clock;
    private final Map<UUID, Map<String, Long>> failures = new ConcurrentHashMap<>();

    Travellers(LongSupplier clock) {
        this.clock = clock;
    }

    void failed(UUID player, String server) {
        var mine = failures.computeIfAbsent(player, p -> new HashMap<>());
        synchronized (mine) {
            mine.put(server, clock.getAsLong());
        }
    }

    void forget(UUID player) {
        failures.remove(player);
    }

    Router.Traveller of(Player player) {
        var excluded = new HashSet<String>();
        var mine = failures.get(player.getUniqueId());
        if (mine != null) {
            synchronized (mine) {
                mine.values().removeIf(at -> clock.getAsLong() - at > FORGET);
                excluded.addAll(mine.keySet());
            }
        }
        return new Router.Traveller(player.getUniqueId(), player.getUsername(), currentServer(player), player.hasPermission(BYPASS), excluded);
    }

    static String currentServer(Player player) {
        return player.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse(null);
    }

    static String name(RegisteredServer server) {
        return server.getServerInfo().getName();
    }
}
