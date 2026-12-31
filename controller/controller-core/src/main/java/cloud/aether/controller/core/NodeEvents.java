package cloud.aether.controller.core;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.Permissions;
import cloud.aether.common.AetherException;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.protocol.message.Handshake;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entry point for everything authenticated nodes report. {@code root} is always the authenticated sender. */
public final class NodeEvents {
    private static final Logger LOG = LoggerFactory.getLogger(NodeEvents.class);

    private final RootRepository roots;
    private final InstanceRepository instances;
    private final ClusterState state;
    private final ClusterView view;
    private final InstanceService service;
    private final PlayerService players;
    private final TemplateService templates;
    private final BackendDirectory backends;
    private final ConsoleHub consoles;
    private final Settings settings;
    private final NodeGateway nodes;
    private final EventBus events;
    private final BackupService backups;
    private final CloudApi api;

    public NodeEvents(RootRepository roots, InstanceRepository instances, ClusterState state, ClusterView view, InstanceService service,
                      PlayerService players, TemplateService templates, BackendDirectory backends, ConsoleHub consoles, Settings settings,
                      NodeGateway nodes, EventBus events, BackupService backups, CloudApi api) {
        this.roots = roots;
        this.instances = instances;
        this.state = state;
        this.view = view;
        this.service = service;
        this.players = players;
        this.templates = templates;
        this.backends = backends;
        this.consoles = consoles;
        this.settings = settings;
        this.nodes = nodes;
        this.events = events;
        this.backups = backups;
        this.api = api;
    }

    public Handshake.NodeSettings settings() {
        return new Handshake.NodeSettings(settings.network().statsIntervalSeconds());
    }

    /** Completes the connection: from here on the node receives work. */
    public Handshake.SnapshotResult onSnapshot(Root root, Handshake.NodeSnapshot snapshot, String remoteAddress) {
        roots.updateFacts(root.id(), snapshot.hostname(), snapshot.hardware());
        backends.resync(root.node().id());
        var discard = service.onSnapshot(root, snapshot.instances());
        state.connected(root.node().id(), remoteAddress);
        LOG.info("Node {} is connected from {} with {} instances", root.name(), remoteAddress, snapshot.instances().size());
        events.publish(EventTypes.NODE_CONNECTED, Permissions.ROOTS_READ, view.root(root.id()));
        instances.findByRoot(root.id()).forEach(consoles::refresh);
        backups.synchronizeSoon(root);
        return new Handshake.SnapshotResult(discard);
    }

    public void onDisconnect(Root root, String reason) {
        if (state.node(root.node().id()).filter(ClusterState.NodeRuntime::connected).isPresent()) {
            state.disconnected(root.node().id());
            LOG.warn("Node {} disconnected: {}", root.name(), reason);
            roots.find(root.id()).ifPresent(r -> events.publish(EventTypes.NODE_DISCONNECTED, Permissions.ROOTS_READ, view.root(r.id())));
        }
    }

    public void onHeartbeat(Root root, NodeMessages.Heartbeat heartbeat) {
        state.heartbeat(root.node().id(), heartbeat.usage(), heartbeat.instances());
    }

    public void onInstanceState(Root root, NodeMessages.InstanceStateChanged report) {
        service.onNodeState(root, report);
        if (report.state() == InstanceState.STARTING) {
            instances.find(report.instanceId()).ifPresent(consoles::refresh);
        }
    }

    public void onBackupFinished(Root root, NodeMessages.BackupFinished event) {
        backups.onFinished(root, event);
    }

    public void onBackupRestored(Root root, NodeMessages.BackupRestored event) {
        backups.onRestored(root, event);
    }

    public void onOutput(Root root, NodeMessages.InstanceOutput output) {
        if (consoles.isWatched(output.instanceId()) && instances.find(output.instanceId()).filter(i -> root.id().equals(i.rootId())).isPresent()) {
            consoles.onOutput(output);
        }
    }

    public void onPlayer(Root root, NodeMessages.PlayerEvent event) {
        players.onEvent(root, event);
    }

    public void onPlayers(Root root, NodeMessages.PlayerSnapshot snapshot) {
        players.onSnapshot(root, snapshot);
    }

    public NodeMessages.TemplateChunk onTemplateFetch(Root root, NodeMessages.TemplateFetch fetch) {
        return templates.chunk(fetch.template(), fetch.version(), fetch.offset());
    }

    public void onBackendsResync(Root root) {
        backends.resync(root.node().id());
    }

    /** Carries out what a plugin asks for, with the permissions of its group. */
    public NodeMessages.CloudResult onCloudCall(Root root, NodeMessages.CloudCall call) {
        var source = instances.find(call.instanceId()).filter(i -> root.id().equals(i.rootId()))
            .orElseThrow(() -> AetherException.notFound("Instance", call.instanceId()));
        return new NodeMessages.CloudResult(api.call(source, call.operation(), call.arguments()));
    }

    /** Relays a plugin message to the nodes that host its recipients. */
    public void onCloudMessage(Root root, NodeMessages.CloudMessage message) {
        var source = instances.find(message.sourceInstance()).filter(i -> root.id().equals(i.rootId()))
            .orElseThrow(() -> AetherException.notFound("Instance", message.sourceInstance()));
        instances.findAll().stream()
            .filter(i -> i.state() == InstanceState.RUNNING && !i.id().equals(source.id()))
            .filter(i -> message.targetGroup() == null || i.group().equalsIgnoreCase(message.targetGroup()))
            .filter(i -> message.targetInstance() == null || i.id().equals(message.targetInstance()) || i.name().equalsIgnoreCase(message.targetInstance()))
            .map(i -> i.rootId()).distinct()
            .forEach(rootId -> roots.find(rootId).ifPresent(target -> nodes.send(target.node().id(), message)));
    }
}
