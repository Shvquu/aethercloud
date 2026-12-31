package cloud.aether.controller.core;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.PlayerSession;
import cloud.aether.api.model.PlayerView;
import cloud.aether.common.AetherException;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.PlayerRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.protocol.message.NodeMessages;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Who is online and where. Proxies are the authority; reports of backend servers only count for players who are not on an
 * AETHER proxy. Visits are stored, and the online list is rebuilt from them and the proxies' snapshots after a restart.
 */
public final class PlayerService {
    private final PlayerRepository repository;
    private final InstanceRepository instances;
    private final InstanceService service;
    private final EventBus events;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, PlayerView> online = new ConcurrentHashMap<>();

    public PlayerService(PlayerRepository repository, InstanceRepository instances, InstanceService service, EventBus events, Clock clock) {
        this.repository = repository;
        this.instances = instances;
        this.service = service;
        this.events = events;
        this.clock = clock;
    }

    public void load() {
        online.clear();
        for (var player : repository.findOpen()) {
            var server = player.serverName() == null ? null : instances.find(player.serverName()).map(Instance::id).orElse(null);
            online.put(player.uuid(), new PlayerView(player.uuid(), player.name(), player.proxyId(), player.proxyName(), server, player.serverName(),
                player.connectedAt()));
        }
    }

    public Collection<PlayerView> online() {
        return online.values().stream().sorted(java.util.Comparator.comparing(PlayerView::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    public int count() {
        return online.size();
    }

    public List<PlayerView> on(Instance instance) {
        return online().stream().filter(p -> instance.id().equals(instance.kind() == InstanceKind.PROXY ? p.proxyId() : p.serverId())).toList();
    }

    public PlayerView require(String uuidOrName) {
        return online.values().stream().filter(p -> p.uuid().toString().equalsIgnoreCase(uuidOrName) || p.name().equalsIgnoreCase(uuidOrName))
            .findFirst().orElseThrow(() -> AetherException.notFound("Online player", uuidOrName));
    }

    public List<PlayerSession> history(String uuidOrName, int limit) {
        UUID uuid = null;
        try {
            uuid = UUID.fromString(uuidOrName);
        } catch (IllegalArgumentException e) {
            // A name.
        }
        return repository.history(uuid, uuid == null ? uuidOrName : null, limit);
    }

    public CompletableFuture<Void> send(PlayerView player, String serverName) {
        var target = instances.find(serverName).filter(i -> i.kind() == InstanceKind.SERVER && i.state() == InstanceState.RUNNING)
            .orElseThrow(() -> AetherException.conflict("Server '" + serverName + "' is not running"));
        var proxy = Optional.ofNullable(player.proxyId()).flatMap(instances::find)
            .orElseThrow(() -> AetherException.conflict(player.name() + " is not connected through an AETHER proxy"));
        return service.send(proxy, new NodeMessages.SendPlayer(proxy.id(), player.uuid(), target.name()), Void.class);
    }

    public CompletableFuture<Void> kick(PlayerView player, String reason) {
        var holder = Optional.ofNullable(player.proxyId() != null ? player.proxyId() : player.serverId()).flatMap(instances::find)
            .orElseThrow(() -> AetherException.conflict(player.name() + " is not connected to a known instance"));
        var text = reason == null || reason.isBlank() ? "Disconnected by an administrator" : reason.substring(0, Math.min(reason.length(), 256));
        return service.send(holder, new NodeMessages.KickPlayer(holder.id(), player.uuid(), text), Void.class);
    }

    // ---- reports -------------------------------------------------------------------------------------------------

    void onEvent(Root root, NodeMessages.PlayerEvent event) {
        var source = source(root, event.instanceId());
        if (source.isEmpty() || event.uuid() == null || event.name() == null) {
            return;
        }
        switch (event.action()) {
            case JOIN -> join(source.get(), event.uuid(), event.name(), event.server(), event.at());
            case SWITCH -> move(source.get(), event.uuid(), event.server());
            case QUIT -> quit(source.get(), event.uuid());
        }
    }

    void onSnapshot(Root root, NodeMessages.PlayerSnapshot snapshot) {
        source(root, snapshot.instanceId()).ifPresent(source -> {
            var present = snapshot.players().stream().collect(Collectors.toMap(NodeMessages.PlayerSnapshot.Player::uuid, p -> p, (a, b) -> a));
            on(source).stream().filter(p -> !present.containsKey(p.uuid())).forEach(p -> quit(source, p.uuid()));
            for (var player : present.values()) {
                var known = online.get(player.uuid());
                if (known == null || source.kind() == InstanceKind.PROXY && !source.id().equals(known.proxyId())) {
                    join(source, player.uuid(), player.name(), player.server(), clock.instant());
                } else if (source.kind() == InstanceKind.PROXY && player.server() != null && !player.server().equals(known.serverName())) {
                    move(source, player.uuid(), player.server());
                }
            }
        });
    }

    private Optional<Instance> source(Root root, String instanceId) {
        return instances.find(instanceId).filter(i -> root.id().equals(i.rootId()));
    }

    private void join(Instance source, UUID uuid, String name, String server, Instant at) {
        var known = online.get(uuid);
        if (source.kind() == InstanceKind.SERVER && known != null) {
            if (!source.id().equals(known.serverId())) {
                place(known, source);
            }
            return;
        }
        if (known != null && source.id().equals(known.proxyId())) {
            return;
        }
        if (known != null) {
            // The proxy that had the player never reported the end of that visit.
            repository.close(uuid, clock.instant());
        }
        var target = source.kind() == InstanceKind.SERVER ? Optional.of(source) : Optional.ofNullable(server).flatMap(instances::find);
        var view = new PlayerView(uuid, name, source.kind() == InstanceKind.PROXY ? source.id() : null,
            source.kind() == InstanceKind.PROXY ? source.name() : null, target.map(Instance::id).orElse(null), target.map(Instance::name).orElse(server),
            at == null ? clock.instant() : at);
        online.put(uuid, view);
        repository.open(view);
        events.publish(EventTypes.PLAYER_CONNECTED, Permissions.PLAYERS_READ, view);
    }

    private void move(Instance proxy, UUID uuid, String server) {
        var known = online.get(uuid);
        if (known != null && proxy.id().equals(known.proxyId()) && server != null) {
            instances.find(server).ifPresent(target -> place(known, target));
        }
    }

    private void place(PlayerView player, Instance server) {
        if (server.id().equals(player.serverId())) {
            return;
        }
        var moved = new PlayerView(player.uuid(), player.name(), player.proxyId(), player.proxyName(), server.id(), server.name(), player.connectedAt());
        online.put(player.uuid(), moved);
        repository.moved(player.uuid(), server.name());
        events.publish(EventTypes.PLAYER_SWITCHED, Permissions.PLAYERS_READ, moved);
    }

    private void quit(Instance source, UUID uuid) {
        var known = online.get(uuid);
        if (known == null) {
            return;
        }
        boolean authoritative = source.kind() == InstanceKind.PROXY ? source.id().equals(known.proxyId())
            : known.proxyId() == null && source.id().equals(known.serverId());
        if (authoritative && online.remove(uuid, known)) {
            repository.close(uuid, clock.instant());
            events.publish(EventTypes.PLAYER_DISCONNECTED, Permissions.PLAYERS_READ, known);
        }
    }

    /** Ends the visits of players whose proxy (or directly joined server) stopped without saying goodbye. */
    void removeOrphans() {
        if (online.isEmpty()) {
            return;
        }
        var alive = instances.findAll().stream().filter(i -> i.state().isActive()).collect(Collectors.toMap(Instance::id, i -> i));
        for (var player : online.values()) {
            var holder = player.proxyId() != null ? player.proxyId() : player.serverId();
            if (holder == null || !alive.containsKey(holder)) {
                if (online.remove(player.uuid(), player)) {
                    repository.close(player.uuid(), clock.instant());
                    events.publish(EventTypes.PLAYER_DISCONNECTED, Permissions.PLAYERS_READ, player);
                }
            }
        }
    }
}
