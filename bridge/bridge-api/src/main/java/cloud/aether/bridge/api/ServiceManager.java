package cloud.aether.bridge.api;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Lets plugins on one server use each other's features through interfaces. */
public interface ServiceManager {
    /**
     * Offers a service until the subscription is closed or the plugin of {@code service} is disabled.
     *
     * @throws IllegalStateException when the type is offered already
     */
    <T> Subscription register(Class<T> type, T service);

    <T> Optional<T> get(Class<T> type);

    /** Completes when the service is offered, which may be right now or never. */
    <T> CompletableFuture<T> whenAvailable(Class<T> type);
}
