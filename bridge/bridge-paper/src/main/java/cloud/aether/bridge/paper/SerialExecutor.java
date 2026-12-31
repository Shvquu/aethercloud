package cloud.aether.bridge.paper;

import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;

/** Runs tasks one after the other on virtual threads. It holds no thread while there is nothing to do. */
final class SerialExecutor implements Executor {
    private static final int LIMIT = 10_000;

    private final Logger log;
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private boolean running;
    private boolean overflowed;

    SerialExecutor(Logger log) {
        this.log = log;
    }

    @Override
    public void execute(Runnable task) {
        synchronized (tasks) {
            if (tasks.size() >= LIMIT) {
                if (!overflowed) {
                    overflowed = true;
                    log.warn("A handler of a plugin does not keep up; events for it are dropped");
                }
                return;
            }
            tasks.add(task);
            if (running) {
                return;
            }
            running = true;
        }
        Thread.ofVirtual().name("aether-events").start(this::drain);
    }

    private void drain() {
        while (true) {
            Runnable task;
            synchronized (tasks) {
                task = tasks.poll();
                if (task == null) {
                    running = false;
                    overflowed = false;
                    return;
                }
            }
            guarded(log, task);
        }
    }

    /** Runs code of a plugin, whose errors must not reach the bridge. */
    static void guarded(Logger log, Runnable task) {
        try {
            task.run();
        } catch (Exception | LinkageError | AssertionError e) {
            log.error("A handler of a plugin failed", e);
        }
    }
}
