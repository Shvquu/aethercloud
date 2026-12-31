package cloud.aether.controller.core;

import cloud.aether.controller.database.Instance;
import cloud.aether.protocol.message.NodeMessages;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Streams console output. Nodes only send the output of instances somebody is watching. */
public final class ConsoleHub {
    private final InstanceService service;
    private final Map<String, List<Consumer<List<String>>>> viewers = new ConcurrentHashMap<>();

    public ConsoleHub(InstanceService service) {
        this.service = service;
    }

    public AutoCloseable watch(Instance instance, Consumer<List<String>> viewer) {
        // Added inside of compute: a list that becomes empty at the same moment is dropped by the last viewer.
        viewers.compute(instance.id(), (id, list) -> {
            var all = list == null ? new CopyOnWriteArrayList<Consumer<List<String>>>() : list;
            all.add(viewer);
            return all;
        });
        toggle(instance, true);
        return () -> {
            var empty = new boolean[1];
            viewers.computeIfPresent(instance.id(), (id, list) -> {
                list.remove(viewer);
                empty[0] = list.isEmpty();
                return empty[0] ? null : list;
            });
            if (empty[0]) {
                toggle(instance, false);
            }
        };
    }

    private void toggle(Instance instance, boolean enabled) {
        service.send(instance, new NodeMessages.WatchOutput(instance.id(), enabled), Void.class).exceptionally(e -> null);
    }

    /** Repeats the subscriptions after an instance (re)started or its node reconnected. */
    void refresh(Instance instance) {
        if (viewers.containsKey(instance.id())) {
            toggle(instance, true);
        }
    }

    boolean isWatched(String instanceId) {
        return viewers.containsKey(instanceId);
    }

    void onOutput(NodeMessages.InstanceOutput output) {
        viewers.getOrDefault(output.instanceId(), List.of()).forEach(v -> v.accept(output.lines()));
    }
}
