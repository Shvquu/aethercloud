package cloud.aether.proxy.velocity;

import cloud.aether.protocol.message.Backends;
import com.velocitypowered.api.proxy.ProxyServer;

import java.util.HashMap;
import java.util.Map;

/** Tells players with a permission which servers of the network started and stopped. */
final class Notifications {
    static final String PERMISSION = "aether.notify";

    private final ProxyServer proxy;
    private final Settings settings;
    /** Names of the running servers by their id, or null until this proxy knows the network. */
    private Map<String, String> running;

    Notifications(ProxyServer proxy, Settings settings) {
        this.proxy = proxy;
        this.settings = settings;
    }

    synchronized void apply(Backends.Snapshot snapshot) {
        var before = running;
        var now = new HashMap<String, String>();
        snapshot.backends().forEach(b -> now.put(b.instanceId(), b.name()));
        running = now;
        if (before == null) {
            // Those started before this proxy did.
            return;
        }
        before.forEach((id, name) -> {
            if (!now.containsKey(id)) {
                announce("message.server-stopped", name);
            }
        });
        now.forEach((id, name) -> {
            if (!before.containsKey(id)) {
                announce("message.server-started", name);
            }
        });
    }

    private void announce(String key, String server) {
        if (settings.template(key).isBlank()) {
            return;
        }
        var text = settings.text(key, server);
        for (var player : proxy.getAllPlayers()) {
            if (player.hasPermission(PERMISSION)) {
                player.sendMessage(text);
            }
        }
    }
}
