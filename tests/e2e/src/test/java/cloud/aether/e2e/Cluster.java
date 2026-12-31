package cloud.aether.e2e;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootRequest;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.network.NodeServer;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.controller.security.TlsIdentity;
import cloud.aether.node.agent.NodeAgent;
import cloud.aether.node.agent.NodeConfig;
import cloud.aether.node.deployment.SoftwareConfig;
import cloud.aether.protocol.Connection;

import java.io.File;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;

/** A complete installation on this machine: one controller and several node agents that run real processes. */
final class Cluster implements AutoCloseable {
    static final Connection.Options OPTIONS = new Connection.Options(Duration.ofMillis(300), Duration.ofSeconds(3), Duration.ofSeconds(10));

    private final Path directory;
    final TestDatabase db = new TestDatabase();
    private final Path software;
    private final Map<String, NodeAgent> agents = new LinkedHashMap<>();
    private final int port;
    private long epoch = 1;
    ControllerCore core;
    private NodeServer server;

    Cluster(Path directory) throws Exception {
        this.directory = directory;
        software = software(directory);
        try (var probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        startController();
        core.settings().updateNetwork(new NetworkSettings("E2E", true, 2));
    }

    static Path software(Path directory) throws Exception {
        var software = Files.createDirectories(directory.resolve("software"));
        for (var name : List.of("paper-26.3", "paper-1.21.11", "purpur-1.21.8", "velocity-latest")) {
            launcher(software.resolve(name + ".jar"), FakeServer.class.getName(), System.getProperty("java.class.path"));
        }
        return software;
    }

    static NodeConfig nodeConfig(Path directory, String name, Path software, int port) {
        return new NodeConfig(List.of("127.0.0.1:" + port), directory.resolve(name).toString(), directory.resolve("plugins").toString(), null, List.of(),
            new SoftwareConfig(null, null, null, false, software.toString()), false, 0, null, 1);
    }

    /** Servers survive their agents by design, so the test has to end them. */
    static void killProcesses(Path directory) {
        var marker = directory.toString();
        ProcessHandle.allProcesses().filter(p -> p.info().commandLine().orElse("").contains(marker)).forEach(ProcessHandle::destroyForcibly);
    }

    /** A tiny jar that starts a class: the class path goes into the manifest. */
    static void launcher(Path target, String mainClass, String classPath) throws Exception {
        var manifest = new Manifest();
        var attributes = manifest.getMainAttributes();
        attributes.putValue("Manifest-Version", "1.0");
        attributes.putValue("Main-Class", mainClass);
        attributes.putValue("Class-Path", Arrays.stream(classPath.split(File.pathSeparator))
            .map(p -> Path.of(p).toUri().toString()).collect(Collectors.joining(" ")));
        new JarOutputStream(Files.newOutputStream(target), manifest).close();
    }

    void startController() throws Exception {
        var identity = TlsIdentity.loadOrCreate(directory.resolve("controller/node.p12"), null);
        server = new NodeServer(identity, new RootRepository(db.database()), "controller-1", OPTIONS);
        core = new ControllerCore(db.database(), server, new ControllerCore.Options(new CoreConfig(4, 8, 5, 1, null), SecurityConfig.defaults(),
            new SecretBox(new byte[32]), identity.fingerprint(), "127.0.0.1:" + port, directory.resolve("controller")), Clock.systemUTC());
        core.controlPlane().start();
        server.start("127.0.0.1", port, epoch++, core.nodeEvents());
    }

    void stopController() throws Exception {
        server.close();
        core.close();
    }

    private NodeConfig config(String name) {
        return nodeConfig(directory, name, software, port);
    }

    void addNode(String name) throws Exception {
        // Below the ports that Linux gives to outgoing connections, and different for each test process.
        int first = 12000 + agents.size() * 200 + (int) (ProcessHandle.current().pid() % 20) * 1000;
        var enrollment = core.roots().register(new RootRequest(name, null, "127.0.0.1", null, null, name, null, null, null, null, null, null,
            new RootLimits(1, 1, 64, 50, first, first + 199)));
        NodeAgent.enroll(config(name), "127.0.0.1:" + port, enrollment.token());
        startNode(name);
    }

    void startNode(String name) throws Exception {
        startNode(name, false);
    }

    /** @param stopServers end the servers together with the agent, as in a container */
    void startNode(String name, boolean stopServers) throws Exception {
        var c = config(name);
        var agent = new NodeAgent(new NodeConfig(c.controllers(), c.dataDirectory(), c.pluginsDirectory(), c.templatesDirectory(), c.javaHomes(), c.software(),
            stopServers, c.consoleMaxMb(), c.backupsDirectory(), c.backupMinFreeMb()), OPTIONS, () -> { });
        agent.start();
        agents.put(name, agent);
        await(() -> core.state().status(core.view().requireRoot(name)) == NodeStatus.ONLINE);
    }

    /** Stops the agent as an upgrade would; its servers keep running. */
    void stopNode(String name) throws Exception {
        agents.remove(name).close();
    }

    Path nodeDirectory(String name) {
        return directory.resolve(name);
    }

    GroupSpec group(InstanceKind kind, String json) {
        return core.groups().create(kind, Json.read(json, GroupSpec.class));
    }

    List<Instance> members(String group) {
        return core.instanceRepository().findByGroup(group);
    }

    List<Instance> awaitRunning(String group, int count) throws InterruptedException {
        await(() -> members(group).size() == count && members(group).stream().allMatch(i -> i.state() == InstanceState.RUNNING));
        return members(group);
    }

    List<String> log(Instance instance) {
        return core.instances().logs(instance, 200).join().lines();
    }

    void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Condition not reached. Instances: " + core.instanceRepository().findAll());
            }
            Thread.sleep(50);
        }
    }

    @Override
    public void close() throws Exception {
        for (var agent : agents.values()) {
            agent.close();
        }
        stopController();
        killProcesses(directory);
        db.close();
    }
}
