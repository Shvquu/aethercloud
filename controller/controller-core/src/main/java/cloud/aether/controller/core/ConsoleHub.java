package cloud.aether.controller.core;

import cloud.aether.controller.database.Instance;
import cloud.aether.protocol.message.NodeMessages;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Streams console output. Nodes only send the output of instances somebody is watching. */
public final class ConsoleHub {
    /**
     * A viewer of a console, until it is closed.
     *
     * @param started completes when all output from now on will arrive. What was written before is in the log. Completes also if
     *                the node does not answer; the stream then starts when it is back.
     */
    public record Watch(CompletableFuture<Void> started, Runnable end) implements AutoCloseable {
        @Override
        public void close() {
            end.run();
        }
    }

    private final InstanceService service;
    private final Map<String, List<Consumer<List<String>>>> viewers = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Void>> changes = new ConcurrentHashMap<>();

    public ConsoleHub(InstanceService service) {
        this.service = service;
    }

    public Watch watch(Instance instance, Consumer<List<String>> viewer) {
        // Added inside of compute: a list that becomes empty at the same moment is dropped by the last viewer.
        viewers.compute(instance.id(), (id, list) -> {
            var all = list == null ? new CopyOnWriteArrayList<Consumer<List<String>>>() : list;
            all.add(viewer);
            return all;
        });
        return new Watch(tellNode(instance), () -> {
            var empty = new boolean[1];
            viewers.computeIfPresent(instance.id(), (id, list) -> {
                list.remove(viewer);
                empty[0] = list.isEmpty();
                return empty[0] ? null : list;
            });
            if (empty[0]) {
                tellNode(instance);
            }
        });
    }

    /**
     * Tells the node whether anybody is watching. Nodes work on requests in parallel, so the next one waits for the answer to the one
     * before; otherwise closing and opening at once could end with the stream turned off.
     */
    private CompletableFuture<Void> tellNode(Instance instance) {
        var change = changes.compute(instance.id(), (id, before) -> (before == null ? CompletableFuture.<Void>completedFuture(null) : before)
            .thenCompose(x -> service.send(instance, new NodeMessages.WatchOutput(id, isWatched(id)), Void.class)).exceptionally(e -> null));
        change.whenComplete((x, e) -> changes.remove(instance.id(), change));
        return change;
    }

    /** Repeats the subscriptions after an instance (re)started or its node reconnected. */
    void refresh(Instance instance) {
        if (viewers.containsKey(instance.id())) {
            tellNode(instance);
        }
    }

    boolean isWatched(String instanceId) {
        return viewers.containsKey(instanceId);
    }

    void onOutput(NodeMessages.InstanceOutput output) {
        viewers.getOrDefault(output.instanceId(), List.of()).forEach(v -> v.accept(output.lines()));
    }
}
