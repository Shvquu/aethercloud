package cloud.aether.controller.core;

import cloud.aether.api.model.CloudEvent;
import cloud.aether.common.util.Ids;
import cloud.aether.common.util.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Publishes infrastructure events. Publishing never blocks: each subscriber has its own queue and thread, so it sees all
 * events in order and a slow subscriber does not hold up the others.
 */
public final class EventBus implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(EventBus.class);

    private record Subscriber(String name, Consumer<CloudEvent> handler, ExecutorService executor) {
    }

    private final Clock clock;
    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();

    public EventBus(Clock clock) {
        this.clock = clock;
    }

    public void publish(String type, String permission, Object data) {
        publish(new CloudEvent(Ids.next("evt"), type, clock.instant(), permission, Json.tree(data)));
    }

    /** Delivers an event that already exists, for example one received from another controller. */
    public void publish(CloudEvent event) {
        for (var subscriber : subscribers) {
            try {
                subscriber.executor().execute(() -> {
                    try {
                        subscriber.handler().accept(event);
                    } catch (RuntimeException e) {
                        LOG.error("Event subscriber '{}' failed on {}", subscriber.name(), event.type(), e);
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                LOG.debug("Subscriber '{}' is closed", subscriber.name());
            }
        }
    }

    public AutoCloseable subscribe(String name, Consumer<CloudEvent> handler) {
        var subscriber = new Subscriber(name, handler, Executors.newSingleThreadExecutor(Thread.ofVirtual().name("aether-events-" + name).factory()));
        subscribers.add(subscriber);
        return () -> {
            subscribers.remove(subscriber);
            subscriber.executor().shutdown();
        };
    }

    @Override
    public void close() {
        subscribers.forEach(s -> s.executor().shutdown());
        subscribers.clear();
    }
}
