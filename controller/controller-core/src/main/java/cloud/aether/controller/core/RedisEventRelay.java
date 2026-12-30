package cloud.aether.controller.core;

import cloud.aether.api.model.CloudEvent;
import cloud.aether.common.util.Json;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shares events between controllers and with external consumers through Redis Pub/Sub. The leader's events reach
 * WebSocket clients of standby controllers this way. Redis is optional; losing it only affects this relay.
 */
public final class RedisEventRelay implements AutoCloseable {
    public static final String CHANNEL = "aether:events";
    private static final Logger LOG = LoggerFactory.getLogger(RedisEventRelay.class);

    /** Wire format: the origin prevents a controller from handling its own events twice. */
    public record Relayed(String origin, CloudEvent event) {
    }

    private final RedisClient client;
    private final StatefulRedisConnection<String, String> publisher;
    private final StatefulRedisPubSubConnection<String, String> subscriber;
    private final AutoCloseable subscription;

    public RedisEventRelay(String url, String controllerId, EventBus events) {
        client = RedisClient.create(url);
        publisher = client.connect();
        subscriber = client.connectPubSub();
        var seen = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<String, Boolean>() {
            @Override
            protected boolean removeEldestEntry(java.util.Map.Entry<String, Boolean> eldest) {
                return size() > 10_000;
            }
        });
        subscriber.addListener(new RedisPubSubAdapter<>() {
            @Override
            public void message(String channel, String message) {
                try {
                    var relayed = Json.read(message, Relayed.class);
                    if (!controllerId.equals(relayed.origin())) {
                        seen.put(relayed.event().id(), true);
                        events.publish(relayed.event());
                    }
                } catch (RuntimeException e) {
                    LOG.warn("Ignored a malformed event from Redis: {}", e.getMessage());
                }
            }
        });
        subscriber.async().subscribe(CHANNEL);
        subscription = events.subscribe("redis", event -> {
            if (seen.remove(event.id()) == null) {
                publisher.async().publish(CHANNEL, Json.write(new Relayed(controllerId, event)));
            }
        });
    }

    public boolean isHealthy() {
        return publisher.isOpen() && subscriber.isOpen();
    }

    @Override
    public void close() throws Exception {
        subscription.close();
        publisher.close();
        subscriber.close();
        client.shutdown();
    }
}
