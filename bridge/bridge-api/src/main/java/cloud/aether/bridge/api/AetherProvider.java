package cloud.aether.bridge.api;

import java.util.concurrent.atomic.AtomicReference;

/** Connects {@link AetherAPI} to its implementation. For AETHER-Bridge and for tests of plugins that use the API. */
public final class AetherProvider {
    private static final AtomicReference<AetherAPI> CURRENT = new AtomicReference<>();

    private AetherProvider() {
    }

    static AetherAPI current() {
        return CURRENT.get();
    }

    public static void set(AetherAPI api) {
        CURRENT.set(api);
    }

    /** Removes {@code api} if it is the current implementation. */
    public static void remove(AetherAPI api) {
        CURRENT.compareAndSet(api, null);
    }
}
