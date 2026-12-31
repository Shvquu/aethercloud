package cloud.aether.bridge.paper;

import cloud.aether.bridge.api.Subscription;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Remembers which plugin made a subscription, so that a disabled plugin leaves nothing behind. */
final class Subscriptions {
    private final Map<Subscription, ClassLoader> owners = new ConcurrentHashMap<>();

    /** @param owner an object of the subscribing plugin, such as its handler */
    Subscription track(Object owner, Runnable onClose) {
        var subscription = new Subscription() {
            @Override
            public void close() {
                if (owners.remove(this) != null) {
                    onClose.run();
                }
            }
        };
        owners.put(subscription, owner.getClass().getClassLoader());
        return subscription;
    }

    void closeOwnedBy(ClassLoader loader) {
        owners.forEach((subscription, owner) -> {
            if (owner == loader) {
                subscription.close();
            }
        });
    }

    void closeAll() {
        owners.keySet().forEach(Subscription::close);
    }
}
