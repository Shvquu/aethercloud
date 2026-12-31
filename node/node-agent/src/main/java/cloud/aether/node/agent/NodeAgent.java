package cloud.aether.node.agent;

import cloud.aether.api.model.LogLines;
import cloud.aether.common.AetherException;
import cloud.aether.node.deployment.Downloads;
import cloud.aether.node.deployment.InstanceFiles;
import cloud.aether.node.deployment.SoftwareRepository;
import cloud.aether.node.deployment.TemplateStore;
import cloud.aether.node.monitoring.MachineMonitor;
import cloud.aether.node.process.ConsoleFile;
import cloud.aether.node.process.JavaRuntimes;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.Handshake;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** The agent on a root server: receives work from the controller, runs it, and reports what happens. */
public final class NodeAgent implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(NodeAgent.class);

    /** Deleting a group with its instances takes longest. */
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(95);

    private final NodeConfig config;
    private final MachineMonitor monitor;
    private final InstanceManager instances;
    private final BackupManager backups;
    private final LinkServer links;
    private final ControllerLink controller;
    private final Backends.View backends = new Backends.View();
    private final Runnable restart;

    /** @param restart ends the agent process so that the service manager starts it again */
    public NodeAgent(NodeConfig config, Connection.Options options, Runnable restart) throws IOException {
        this.config = config;
        this.restart = restart;
        var identity = NodeIdentity.load(config)
            .orElseThrow(() -> AetherException.conflict("This node is not enrolled; run 'aether-node enroll' with a token from 'aether root register'"));
        Files.createDirectories(config.data());
        Files.createDirectories(config.templates());
        monitor = new MachineMonitor(config.data());
        var java = JavaRuntimes.discover(config.javaHomes().stream().map(Path::of).toList());
        var software = new SoftwareRepository(config.software(), config.data().resolve("software"), java);
        var templates = new TemplateStore(config.data().resolve("template-cache"), config.templates(), new Downloads(config.software().userAgent()),
            fetch -> controller().request(fetch, NodeMessages.TemplateChunk.class).join());
        instances = new InstanceManager(config, identity.name(), java, software, new InstanceFiles(templates, Path.of(config.pluginsDirectory())), monitor,
            new InstanceManager.Output() {
                @Override
                public void state(NodeMessages.InstanceStateChanged event) {
                    controller().publish(event);
                }

                @Override
                public void console(NodeMessages.InstanceOutput output) {
                    controller().sendDroppable(output);
                }
            });
        backups = new BackupManager(config, identity.name(), instances, event -> controller().publish(event));
        links = new LinkServer(new Plugins(), options, config.data().resolve("link-port"));
        instances.useLink(links);
        controller = new ControllerLink(identity, config.controllers(), config.data().resolve("controller-epoch"), options, new Controller());
    }

    private ControllerLink controller() {
        return controller;
    }

    public void start() throws IOException {
        links.start();
        instances.adopt();
        backups.recover();
        controller.start();
        LOG.info("Node agent is running; data directory {}", config.data());
    }

    public boolean isConnected() {
        return controller.isConnected();
    }

    /** What plugins inside managed processes may do. */
    private final class Plugins implements LinkServer.Handler {
        @Override
        public String token(String instanceId) {
            return instances.token(instanceId);
        }

        @Override
        public LinkMessages.InstanceInfo info(String instanceId) {
            return instances.info(instanceId);
        }

        @Override
        public void ready(String instanceId) {
            instances.ready(instanceId);
        }

        @Override
        public void status(String instanceId, LinkMessages.Status status) {
            instances.status(instanceId, status);
        }

        @Override
        public void player(NodeMessages.PlayerEvent event) {
            controller.publish(event);
        }

        @Override
        public void players(NodeMessages.PlayerSnapshot snapshot) {
            controller.send(snapshot);
        }

        @Override
        public void message(NodeMessages.CloudMessage message) {
            controller.send(message);
        }

        @Override
        public Backends.Snapshot backends() {
            return backends.snapshot();
        }

        @Override
        public CompletableFuture<NodeMessages.CloudResult> call(NodeMessages.CloudCall call) {
            return controller.request(call, NodeMessages.CloudResult.class, CALL_TIMEOUT);
        }
    }

    /** What the controller may ask for. */
    private final class Controller implements ControllerLink.Handler {
        @Override
        public Handshake.NodeSnapshot snapshot() {
            return new Handshake.NodeSnapshot(hostname(), monitor.hardware(), instances.reports());
        }

        @Override
        public void connected(Handshake.NodeSnapshot sent, Handshake.SnapshotResult result) {
            instances.repeatChanges(sent.instances());
            for (var id : result.discard()) {
                Thread.ofVirtual().name("aether-discard").start(() -> {
                    try {
                        instances.discard(id);
                    } catch (RuntimeException e) {
                        LOG.warn("Cannot discard {}: {}", id, AetherException.describe(e));
                    }
                });
            }
        }

        @Override
        public Object heartbeat() {
            return new NodeMessages.Heartbeat(monitor.usage(), instances.stats());
        }

        @Override
        public void register(Dispatcher<Connection> dispatcher) {
            dispatcher
                .onRequest(NodeMessages.StartInstance.class, (c, m) -> run(() -> instances.start(m)))
                .onRequest(NodeMessages.StopInstance.class, (c, m) -> run(() -> instances.stop(m.instanceId(), m.force(), m.reason())))
                .onRequest(NodeMessages.DeleteInstance.class, (c, m) -> run(() -> instances.delete(m.instanceId())))
                .onRequest(NodeMessages.KeepFiles.class, (c, m) -> run(() -> instances.keepFiles(m.instanceId())))
                .onRequest(NodeMessages.SetFilesAside.class, (c, m) -> run(() -> instances.setFilesAside(m.instanceId(), m.name())))
                .onRequest(NodeMessages.ConsoleCommand.class, (c, m) -> run(() -> instances.command(m.instanceId(), m.command())))
                .onRequest(NodeMessages.FetchLogs.class, (c, m) -> new LogLines(m.instanceId(), instances.logs(m.instanceId(), m.lines())))
                .onRequest(NodeMessages.WatchOutput.class, (c, m) -> run(() -> instances.watch(m.instanceId(), m.enabled())))
                .onRequest(NodeMessages.InstanceMetadata.class, (c, m) -> run(() -> instances.metadata(m)))
                .onRequest(NodeMessages.ListFiles.class, (c, m) -> new NodeMessages.FileListing(FileAccess.list(instances.workingDirectory(m.instanceId()), m.path())))
                .onRequest(NodeMessages.ReadFile.class, (c, m) -> FileAccess.read(instances.workingDirectory(m.instanceId()), m.path()))
                .onRequest(NodeMessages.WriteFile.class, (c, m) -> FileAccess.write(instances.workingDirectory(m.instanceId()), m.file()))
                .onRequest(NodeMessages.CreateBackup.class, (c, m) -> run(() -> backups.create(m)))
                .onRequest(NodeMessages.RestoreBackup.class, (c, m) -> run(() -> backups.restore(m)))
                .onRequest(NodeMessages.DeleteBackup.class, (c, m) -> run(() -> backups.delete(m)))
                .onRequest(NodeMessages.ListBackups.class, (c, m) -> backups.list())
                .onRequest(NodeMessages.ListProcesses.class, (c, m) -> new NodeMessages.ProcessList(instances.processes()))
                .onRequest(NodeMessages.AgentLogs.class, (c, m) -> new LogLines(null, new ConsoleFile(config.data().resolve("logs/node.log"), Long.MAX_VALUE)
                    .tail(Math.clamp(m.lines(), 1, 5000))))
                .onRequest(NodeMessages.RestartAgent.class, (c, m) -> {
                    LOG.info("Restarting on request of the controller");
                    Thread.ofPlatform().name("aether-restart").start(restart);
                    return null;
                })
                .onRequest(NodeMessages.SendPlayer.class, (c, m) -> links.request(m.proxyInstanceId(), new LinkMessages.SendPlayer(m.uuid(), m.server(), m.group()),
                    Void.class))
                .onRequest(NodeMessages.ShowMessage.class, (c, m) -> links.request(m.instanceId(), new LinkMessages.ShowMessage(m.players(), m.message()), Void.class))
                .onRequest(NodeMessages.KickPlayer.class, (c, m) -> links.request(m.instanceId(), new LinkMessages.KickPlayer(m.uuid(), m.reason()), Void.class))
                .onEvent(Backends.Snapshot.class, (c, m) -> {
                    backends.apply(m);
                    links.broadcast(m);
                })
                .onEvent(Backends.Delta.class, (c, m) -> {
                    if (backends.apply(m)) {
                        links.broadcast(m);
                    } else {
                        c.send(new Backends.Resync());
                    }
                })
                .onEvent(NodeMessages.CloudMessage.class, (c, m) -> instances.matching(m.targetGroup(), m.targetInstance()).stream()
                    .filter(id -> !id.equals(m.sourceInstance())).forEach(id -> links.send(id, m)));
        }

        private static Object run(Runnable action) {
            action.run();
            return null;
        }
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "unknown";
        }
    }

    /** Ends the agent. Servers keep running unless the configuration says otherwise. */
    @Override
    public void close() throws IOException {
        backups.close();
        if (config.stopServersOnShutdown() || machineIsShuttingDown()) {
            LOG.info("Stopping all servers");
            instances.stopAll(Duration.ofSeconds(90));
        }
        controller.flush(undelivered -> {
            if (undelivered > 0) {
                LOG.warn("{} events could not be delivered; the controller learns the state from the next snapshot", undelivered);
            }
        });
        controller.close();
        instances.close();
        links.close();
    }

    /** Servers outlive the agent, but not the machine. Asks systemd, which knows whether the machine is about to stop or restart. */
    private static boolean machineIsShuttingDown() {
        try {
            var process = new ProcessBuilder("systemctl", "is-system-running").redirectErrorStream(true).start();
            process.getOutputStream().close();
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }
            return new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip().equals("stopping");
        } catch (IOException e) {
            return false; // Not managed by systemd.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Redeems an enrollment token and stores the node's identity. */
    public static void enroll(NodeConfig config, String controller, String token) throws Exception {
        var identity = ControllerConnector.enroll(controller, token);
        identity.save(config);
        // The new controller counts its terms on its own.
        Files.deleteIfExists(config.data().resolve("controller-epoch"));
        LOG.info("Enrolled as '{}'", identity.name());
    }

}
