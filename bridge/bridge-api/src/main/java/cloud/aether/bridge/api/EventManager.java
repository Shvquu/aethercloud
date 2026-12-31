package cloud.aether.bridge.api;

import cloud.aether.bridge.api.event.AetherEvent;

import java.util.function.Consumer;

/** Tells plugins what happens in the network. */
public interface EventManager {
    /**
     * Calls {@code handler} for every event of the type or its subtypes, in order, on a thread of its own. The handler may
     * block, but must not use parts of the Bukkit API that belong to the main thread; use {@link #subscribeSync} for that.
     */
    <E extends AetherEvent> Subscription subscribe(Class<E> type, Consumer<? super E> handler);

    /** Like {@link #subscribe}, on the server's main thread (on Folia: the global region). The handler must be quick. */
    <E extends AetherEvent> Subscription subscribeSync(Class<E> type, Consumer<? super E> handler);
}
