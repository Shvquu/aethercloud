package cloud.aether.proxy.velocity;

import cloud.aether.protocol.message.Backends;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Registers the running servers of the network on the proxy. Servers from {@code velocity.toml} are left alone. */
final class ServerRegistry {
    private final ProxyServer proxy;
    private final Logger log;
    private final Map<String, ServerInfo> registered = new HashMap<>();
    private final Set<String> conflicts = new HashSet<>();

    ServerRegistry(ProxyServer proxy, Logger log) {
        this.proxy = proxy;
        this.log = log;
    }

    synchronized void apply(Backends.Snapshot snapshot) {
        var wanted = new HashMap<String, ServerInfo>();
        for (var backend : snapshot.backends()) {
            wanted.put(backend.name(), new ServerInfo(backend.name(), new InetSocketAddress(backend.host(), backend.port())));
        }
        registered.entrySet().removeIf(entry -> {
            if (entry.getValue().equals(wanted.get(entry.getKey()))) {
                return false;
            }
            proxy.unregisterServer(entry.getValue());
            log.info("Server {} is gone", entry.getKey());
            return true;
        });
        wanted.forEach((name, info) -> {
            if (registered.containsKey(name)) {
                return;
            }
            if (proxy.getServer(name).isPresent()) {
                if (conflicts.add(name)) {
                    log.warn("velocity.toml defines a server named {}; the one of the network cannot be used until it is removed there", name);
                }
                return;
            }
            proxy.registerServer(info);
            registered.put(name, info);
            log.info("Server {} is available", name);
        });
        conflicts.retainAll(wanted.keySet());
    }
}
