package cloud.aether.bridge.paper;

import cloud.aether.bridge.api.CloudServer;
import cloud.aether.bridge.api.ServerManager;
import cloud.aether.bridge.api.event.AetherEvent;
import cloud.aether.bridge.api.event.ServerOfflineEvent;
import cloud.aether.bridge.api.event.ServerOnlineEvent;
import cloud.aether.bridge.api.event.ServerUpdatedEvent;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class BridgeServers implements ServerManager {
    private record State(Map<String, CloudServer> servers, List<String> groups) {
    }

    private final Supplier<LinkMessages.InstanceInfo> instance;
    private final Supplier<LinkMessages.Status> status;
    private final String minecraftVersion;
    private final Consumer<AetherEvent> events;
    private volatile State state = new State(Map.of(), List.of());

    BridgeServers(Supplier<LinkMessages.InstanceInfo> instance, Supplier<LinkMessages.Status> status, String minecraftVersion, Consumer<AetherEvent> events) {
        this.instance = instance;
        this.status = status;
        this.minecraftVersion = minecraftVersion;
        this.events = events;
    }

    /** Takes over the node's view of the network and reports what is different. */
    synchronized void apply(Backends.Snapshot snapshot) {
        var next = new LinkedHashMap<String, CloudServer>();
        snapshot.backends().stream().sorted(Comparator.comparing(Backends.Backend::name))
            .forEach(b -> next.put(b.instanceId(), new CloudServer(b.instanceId(), b.name(), b.group(), b.players(), b.maxPlayers(), b.load(), b.maintenance(),
                b.minecraftVersion())));
        var previous = state.servers;
        state = new State(java.util.Collections.unmodifiableMap(next), snapshot.groups().stream().map(Backends.GroupRoute::group).toList());
        previous.values().stream().filter(s -> !next.containsKey(s.id())).forEach(s -> events.accept(new ServerOfflineEvent(s)));
        for (var server : next.values()) {
            var old = previous.get(server.id());
            if (old == null) {
                events.accept(new ServerOnlineEvent(server));
            } else if (!old.equals(server)) {
                events.accept(new ServerUpdatedEvent(old, server));
            }
        }
    }

    @Override
    public CloudServer getCurrentServer() {
        var me = instance.get();
        var now = status.get();
        var known = state.servers.get(me.instanceId());
        return new CloudServer(me.instanceId(), me.name(), me.group(), now.players(), now.maxPlayers(), known == null ? 0 : known.load(), me.maintenance(),
            minecraftVersion);
    }

    @Override
    public String getNodeName() {
        return instance.get().node();
    }

    @Override
    public Map<String, String> getMetadata() {
        return Map.copyOf(instance.get().attributes());
    }

    @Override
    public Optional<CloudServer> getServer(String nameOrId) {
        var servers = state.servers;
        var byId = servers.get(nameOrId);
        return byId != null ? Optional.of(byId) : servers.values().stream().filter(s -> s.name().equalsIgnoreCase(nameOrId)).findFirst();
    }

    @Override
    public Collection<CloudServer> getServers() {
        return state.servers.values();
    }

    @Override
    public List<CloudServer> getServers(String group) {
        return state.servers.values().stream().filter(s -> s.group().equalsIgnoreCase(group)).toList();
    }

    @Override
    public Collection<String> getGroups() {
        return state.groups;
    }
}
