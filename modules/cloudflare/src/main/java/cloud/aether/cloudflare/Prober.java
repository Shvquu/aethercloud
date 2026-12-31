package cloud.aether.cloudflare;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** Finds out whether endpoints accept TCP connections from outside their node. */
final class Prober {
    /** One lost packet must not change DNS. */
    static final int FAILURES = 2;
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final Map<Endpoint, Integer> failures = new ConcurrentHashMap<>();

    /** Endpoints that were never probed count as healthy, so that enabling the probe does not remove anything by itself. */
    boolean isHealthy(Endpoint endpoint) {
        return failures.getOrDefault(endpoint, 0) < FAILURES;
    }

    /** Probes all endpoints at once and forgets those that are not listed anymore. Returns whether the health of any changed. */
    boolean probe(Collection<Endpoint> endpoints) {
        failures.keySet().retainAll(endpoints);
        var changed = new java.util.concurrent.atomic.AtomicBoolean();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var endpoint : endpoints) {
                workers.execute(() -> {
                    boolean before = isHealthy(endpoint);
                    int count = connects(endpoint) ? 0 : failures.getOrDefault(endpoint, 0) + 1;
                    failures.put(endpoint, count);
                    if (before != isHealthy(endpoint)) {
                        changed.set(true);
                    }
                });
            }
        }
        return changed.get();
    }

    private static boolean connects(Endpoint endpoint) {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(endpoint.host(), endpoint.port()), (int) TIMEOUT.toMillis());
            return true;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }
}
