package cloud.aether.bridge.paper;

import cloud.aether.bridge.api.ServiceManager;
import cloud.aether.bridge.api.Subscription;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

final class BridgeServices implements ServiceManager {
    private final Subscriptions subscriptions;
    private final Map<Class<?>, CompletableFuture<Object>> services = new ConcurrentHashMap<>();

    BridgeServices(Subscriptions subscriptions) {
        this.subscriptions = subscriptions;
    }

    @Override
    public <T> Subscription register(Class<T> type, T service) {
        Objects.requireNonNull(service);
        if (!slot(type).complete(service)) {
            throw new IllegalStateException(type.getName() + " is already offered by another plugin");
        }
        return subscriptions.track(service, () -> services.computeIfPresent(type, (t, slot) -> slot.getNow(null) == service ? null : slot));
    }

    @Override
    public <T> Optional<T> get(Class<T> type) {
        var slot = services.get(type);
        return slot == null ? Optional.empty() : Optional.ofNullable(type.cast(slot.getNow(null)));
    }

    @Override
    public <T> CompletableFuture<T> whenAvailable(Class<T> type) {
        return slot(type).thenApply(type::cast);
    }

    private CompletableFuture<Object> slot(Class<?> type) {
        return services.computeIfAbsent(type, t -> new CompletableFuture<>());
    }
}
