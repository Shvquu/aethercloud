package cloud.aether.controller.security;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/** Token buckets per key. State is local to the active controller. */
public final class RateLimiter {
    private static final int MAX_KEYS = 100_000;

    private record Bucket(double tokens, long updatedAt) {
    }

    private final double capacity;
    private final Clock clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public RateLimiter(int perMinute, Clock clock) {
        this.capacity = perMinute;
        this.clock = clock;
    }

    public boolean tryAcquire(String key) {
        long now = clock.millis();
        if (buckets.size() > MAX_KEYS) {
            buckets.values().removeIf(b -> now - b.updatedAt() > 60_000);
        }
        var allowed = new boolean[1];
        buckets.compute(key, (k, bucket) -> {
            double tokens = bucket == null ? capacity : Math.min(capacity, bucket.tokens() + (now - bucket.updatedAt()) * capacity / 60_000);
            allowed[0] = tokens >= 1;
            return new Bucket(allowed[0] ? tokens - 1 : tokens, now);
        });
        return allowed[0];
    }

    public void acquire(String key) {
        if (!tryAcquire(key)) {
            throw new AetherException(ErrorCode.RATE_LIMITED, "Too many requests, try again in a moment");
        }
    }
}
