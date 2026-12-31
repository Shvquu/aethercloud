package cloud.aether.bridge.paper;

import cloud.aether.bridge.api.EventManager;
import cloud.aether.bridge.api.Subscription;
import cloud.aether.bridge.api.event.AetherEvent;
import org.slf4j.Logger;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

final class BridgeEvents implements EventManager {
    private record Handler(Class<?> type, Consumer<AetherEvent> consumer, Executor executor) {
    }

    private final Logger log;
    private final Subscriptions subscriptions;
    private final Executor mainThread;
    private final List<Handler> handlers = new CopyOnWriteArrayList<>();

    BridgeEvents(Logger log, Subscriptions subscriptions, Executor mainThread) {
        this.log = log;
        this.subscriptions = subscriptions;
        this.mainThread = mainThread;
    }

    @Override
    public <E extends AetherEvent> Subscription subscribe(Class<E> type, Consumer<? super E> handler) {
        return add(type, handler, new SerialExecutor(log));
    }

    @Override
    public <E extends AetherEvent> Subscription subscribeSync(Class<E> type, Consumer<? super E> handler) {
        return add(type, handler, task -> mainThread.execute(() -> SerialExecutor.guarded(log, task)));
    }

    private <E extends AetherEvent> Subscription add(Class<E> type, Consumer<? super E> consumer, Executor executor) {
        var handler = new Handler(type, event -> consumer.accept(type.cast(event)), executor);
        handlers.add(handler);
        return subscriptions.track(consumer, () -> handlers.remove(handler));
    }

    void fire(AetherEvent event) {
        for (var handler : handlers) {
            if (handler.type.isInstance(event)) {
                handler.executor.execute(() -> handler.consumer.accept(event));
            }
        }
    }
}
