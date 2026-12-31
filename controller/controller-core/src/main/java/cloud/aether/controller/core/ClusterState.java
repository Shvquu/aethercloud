package cloud.aether.controller.core;

import cloud.aether.api.model.InstanceStats;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.ResourceUsage;
import cloud.aether.controller.database.Root;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Volatile runtime state: connections, heartbeats and live measurements. Everything here is rebuilt from the nodes after
 * a controller restart; durable facts live in the database.
 */
public final class ClusterState {
    public record NodeRuntime(boolean connected, String remoteAddress, Instant connectedSince, Instant lastHeartbeat, ResourceUsage usage) {
    }

    private final CoreConfig config;
    private final Clock clock;
    private final Map<String, NodeRuntime> nodes = new ConcurrentHashMap<>();
    private final Map<String, InstanceStats> stats = new ConcurrentHashMap<>();
    private volatile Instant activeSince;

    public ClusterState(CoreConfig config, Clock clock) {
        this.config = config;
        this.clock = clock;
        this.activeSince = clock.instant();
    }

    /** Starts a leadership term. Nodes get the full timeout to connect before they count as unreachable. */
    public void reset() {
        activeSince = clock.instant();
        nodes.clear();
        stats.clear();
    }

    public void connected(String nodeId, String remoteAddress) {
        var now = clock.instant();
        nodes.put(nodeId, new NodeRuntime(true, remoteAddress, now, now, null));
    }

    public void disconnected(String nodeId) {
        nodes.computeIfPresent(nodeId, (id, n) -> new NodeRuntime(false, n.remoteAddress(), null, n.lastHeartbeat(), n.usage()));
    }

    public void heartbeat(String nodeId, ResourceUsage usage, List<InstanceStats> instances) {
        var now = clock.instant();
        nodes.computeIfPresent(nodeId, (id, n) -> new NodeRuntime(n.connected(), n.remoteAddress(), n.connectedSince(), now, usage));
        instances.forEach(s -> stats.put(s.instanceId(), s));
    }

    public Optional<NodeRuntime> node(String nodeId) {
        return Optional.ofNullable(nodes.get(nodeId));
    }

    public Set<String> connectedNodes() {
        return nodes.entrySet().stream().filter(e -> e.getValue().connected()).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
    }

    public Optional<InstanceStats> stats(String instanceId) {
        return Optional.ofNullable(stats.get(instanceId));
    }

    public int players(String instanceId) {
        var current = stats.get(instanceId);
        return current == null ? 0 : current.players();
    }

    public void forgetInstance(String instanceId) {
        stats.remove(instanceId);
    }

    public void forgetNode(String nodeId) {
        nodes.remove(nodeId);
    }

    public NodeStatus status(Root root) {
        if (root.node().publicKey() == null) {
            return NodeStatus.AWAITING_ENROLLMENT;
        }
        var runtime = nodes.get(root.node().id());
        var last = runtime == null ? activeSince : runtime.lastHeartbeat();
        var silence = Duration.between(last, clock.instant()).toSeconds();
        if (silence >= config.unreachableAfterSeconds()) {
            return NodeStatus.UNREACHABLE;
        }
        return runtime != null && runtime.connected() && silence < config.degradedAfterSeconds() ? NodeStatus.ONLINE : NodeStatus.DEGRADED;
    }
}
