package cloud.aether.common.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Executor factories. Blocking work runs on virtual threads, timers on one small platform pool. */
public final class Threads {
    private static final Logger LOG = LoggerFactory.getLogger(Threads.class);

    private Threads() {
    }

    public static ExecutorService virtual(String name) {
        return Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name(name + "-", 0).factory());
    }

    public static ScheduledExecutorService scheduler(String name) {
        return Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name(name + "-", 0).factory());
    }

    /**
     * Runs {@code task} on {@code workers} at a fixed delay. Failures are logged and never cancel the schedule,
     * and a run never overlaps the previous one.
     */
    public static AutoCloseable repeat(ScheduledExecutorService timer, ExecutorService workers, String name, Duration delay, Runnable task) {
        var running = new java.util.concurrent.atomic.AtomicBoolean();
        var future = timer.scheduleWithFixedDelay(() -> {
            if (!running.compareAndSet(false, true)) {
                return;
            }
            try {
                workers.execute(() -> {
                    try {
                        task.run();
                    } catch (RuntimeException e) {
                        LOG.error("Background task '{}' failed", name, e);
                    } finally {
                        running.set(false);
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                running.set(false);
            }
        }, delay.toMillis(), delay.toMillis(), TimeUnit.MILLISECONDS);
        return () -> future.cancel(false);
    }
}
