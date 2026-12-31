package cloud.aether.e2e;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceStats;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.ResourceUsage;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootRequest;
import cloud.aether.common.util.Json;
import cloud.aether.controller.api.ControllerConfig;
import cloud.aether.controller.api.ControllerMain;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.DatabaseConfig;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.Outbox;
import cloud.aether.protocol.Protocol;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.Handshake;
import cloud.aether.protocol.message.NodeMessages;
import cloud.aether.sdk.AetherClient;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Measures the controller with many simulated nodes: {@code ./gradlew :tests:e2e:load -Pnodes=50 -Pservers=1000 -Pplayers=10000}.
 * The controller is a real process with a real database. The nodes speak the real protocol, but their servers do not exist.
 */
public final class LoadTest {
    private static final Duration HEARTBEAT = Duration.ofSeconds(5);
    private static final AtomicLong BACKEND_MESSAGES = new AtomicLong();

    private LoadTest() {
    }

    /** The controller process. Arguments: HTTP port, database URL, user, password, directory. */
    public static final class Controller {
        private Controller() {
        }

        public static void main(String[] args) {
            int port = Integer.parseInt(args[0]);
            ControllerMain.start(new ControllerConfig("load", args[4], args[4] + "/none", args[4] + "/none", new ControllerConfig.Http("127.0.0.1", port, null, null),
                new ControllerConfig.Nodes("127.0.0.1", port + 1, "127.0.0.1:" + (port + 1), null), new DatabaseConfig(args[1], args[2], args[3], 0), null,
                CoreConfig.defaults(), new SecurityConfig(0, 0, 1_000_000, 100, null, null)));
        }
    }

    private static final class SimulatedNode {
        final Connection connection;
        final Outbox outbox = new Outbox(10_000);
        final Map<String, NodeMessages.StartInstance> running = new ConcurrentHashMap<>();
        final Map<String, AtomicLong> players = new ConcurrentHashMap<>();

        SimulatedNode(int port, String token) throws Exception {
            KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            var fingerprint = token.split("\\.")[1];
            String nodeId;
            try (var enrolling = open(port, new CompletableFuture<>())) {
                nodeId = enrolling.request(new Handshake.Enroll(token, Base64.getEncoder().encodeToString(keys.getPublic().getEncoded())), Handshake.Enrolled.class)
                    .get(20, TimeUnit.SECONDS).nodeId();
            }
            var hello = new CompletableFuture<Handshake.Hello>();
            connection = open(port, hello);
            var signer = Signature.getInstance("Ed25519");
            signer.initSign(keys.getPrivate());
            signer.update(Protocol.authenticationPayload(hello.get(20, TimeUnit.SECONDS).nonce(), nodeId, "boot", fingerprint));
            connection.request(new Handshake.Authenticate(nodeId, "boot", 1, 1, "load", List.of(), Base64.getEncoder().encodeToString(signer.sign())),
                Handshake.Authenticated.class).get(20, TimeUnit.SECONDS);
            connection.request(new Handshake.NodeSnapshot("load", new HardwareInfo("Linux", "amd64", "Simulated", 64, 512_000, 2_000_000, "25"), List.of()),
                Handshake.SnapshotResult.class).get(20, TimeUnit.SECONDS);
            outbox.attach(connection);
        }

        private Connection open(int port, CompletableFuture<Handshake.Hello> hello) throws Exception {
            var context = SSLContext.getInstance("TLSv1.3");
            context.init(null, new TrustManager[] {new AnyCertificate()}, null);
            var result = new Connection(context.getSocketFactory().createSocket("127.0.0.1", port), Connection.Options.DEFAULT);
            result.markAuthenticated();
            result.start(result, new Dispatcher<Connection>()
                .onEvent(Handshake.Hello.class, (c, m) -> hello.complete(m))
                .onEvent(Backends.Snapshot.class, (c, m) -> BACKEND_MESSAGES.incrementAndGet())
                .onEvent(Backends.Delta.class, (c, m) -> BACKEND_MESSAGES.incrementAndGet())
                .onRequest(NodeMessages.StartInstance.class, (c, m) -> {
                    running.put(m.instanceId(), m);
                    players.put(m.instanceId(), new AtomicLong());
                    outbox.publish(new NodeMessages.InstanceStateChanged(m.instanceId(), InstanceState.STARTING, null, null, List.of(), Instant.now()));
                    outbox.publish(new NodeMessages.InstanceStateChanged(m.instanceId(), InstanceState.RUNNING, null, null, List.of(), Instant.now()));
                    return null;
                }));
            return result;
        }

        void heartbeat() {
            connection.send(new NodeMessages.Heartbeat(new ResourceUsage(35, 12, 200_000, 512_000, 100_000, 2_000_000, 1_000_000, 1_000_000, 1000),
                running.values().stream().map(s -> new InstanceStats(s.instanceId(), 20 + Math.random() * 30, 900, 500, 1024,
                    players.get(s.instanceId()).intValue(), 100, 20.0, 12.0, 1000)).toList()));
        }

        private void player(String instance, NodeMessages.PlayerEvent.Action action, UUID uuid, String name, String server) {
            outbox.publish(new NodeMessages.PlayerEvent(instance, action, uuid, name, server, Instant.now()));
        }
    }

    private static final class AnyCertificate implements X509TrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    public static void main(String[] args) throws Exception {
        int nodeCount = Integer.parseInt(args[0]);
        int serverCount = Integer.parseInt(args[1]);
        int playerCount = Integer.parseInt(args[2]);
        int port = 7510;
        var directory = Files.createTempDirectory("aether-load");
        var db = new TestDatabase();
        var process = controller(port, db, directory);
        var url = "http://127.0.0.1:" + port;
        try (var timer = Executors.newScheduledThreadPool(2)) {
            var token = new String[1];
            try (var login = AetherClient.builder().url(url).build()) {
                until(() -> (token[0] = login.accounts().login("admin", "correct-horse-battery").join().token()) != null);
            }
            var aether = AetherClient.builder().url(url).token(token[0]).build();
            // The controller starts no servers before somebody accepted the EULA. None of these servers is real.
            aether.system().updateSettings(new NetworkSettings("Load", true, 5)).join();
            report("nodes", nodeCount);
            report("servers", serverCount);
            report("players", playerCount);

            var nodes = new ArrayList<SimulatedNode>();
            for (int i = 0; i < nodeCount; i++) {
                var enrollment = aether.roots().register(new RootRequest("root-" + i, null, "203.0.113." + i, null, null, "eu", null, null, null, null, null, null,
                    new RootLimits(1, 1, 64, 1000, 20000, 29999))).join();
                nodes.add(new SimulatedNode(port + 1, enrollment.token()));
            }
            timer.scheduleAtFixedRate(() -> nodes.forEach(SimulatedNode::heartbeat), 0, HEARTBEAT.toMillis(), TimeUnit.MILLISECONDS);

            // ---- scaling out ----
            var cpu = cpu(process);
            long start = System.nanoTime();
            int groups = 10;
            for (int i = 0; i < groups; i++) {
                aether.groups().create(Json.read("""
                    {"name":"Game%d","type":"PAPER","minecraftVersion":"26.3","minServers":%d,"maxServers":%d,"memory":{"min":512,"max":1024},
                     "resources":{"ramLimit":1536,"cpuLimit":1,"diskMb":64}}""".formatted(i, serverCount / groups, serverCount / groups + 10), GroupSpec.class)).join();
            }
            aether.proxyGroups().create(Json.read("""
                {"name":"Proxy","type":"VELOCITY","minecraftVersion":"latest","minServers":4,"maxServers":4,"memory":{"min":512,"max":1024},
                 "resources":{"ramLimit":1536,"cpuLimit":1,"diskMb":64}}""", GroupSpec.class)).join();
            until(() -> nodes.stream().mapToInt(n -> n.running.size()).sum() >= serverCount / groups * groups + 4
                && aether.servers().list().join().stream().allMatch(s -> s.state() == InstanceState.RUNNING));
            report("all servers running after s", seconds(start));
            report("controller CPU s for it", cpu(process) - cpu);

            // ---- players ----
            var servers = aether.servers().list().join();
            var proxies = aether.proxies().list().join();
            cpu = cpu(process);
            start = System.nanoTime();
            for (int i = 0; i < playerCount; i++) {
                var proxy = proxies.get(i % proxies.size());
                var server = servers.get(i % servers.size());
                var node = nodeOf(nodes, proxy);
                node.player(proxy.id(), NodeMessages.PlayerEvent.Action.JOIN, new UUID(1, i), "Player" + i, server.name());
                nodeOf(nodes, server).players.get(server.id()).incrementAndGet();
            }
            until(() -> aether.system().statistics().join().players() == playerCount);
            report("player joins per s", playerCount / seconds(start));
            report("controller CPU ms per join", (cpu(process) - cpu) * 1000 / playerCount);

            // ---- idle ----
            Thread.sleep(3000);
            cpu = cpu(process);
            long messages = BACKEND_MESSAGES.get();
            start = System.nanoTime();
            Thread.sleep(20_000);
            report("CPU cores used without requests", (cpu(process) - cpu) / seconds(start));
            report("directory messages per s", (BACKEND_MESSAGES.get() - messages) / seconds(start));

            // ---- API ----
            measure("GET /servers", 200, () -> aether.servers().list().join());
            measure("GET /servers/{id}", 1000, () -> aether.servers().get(servers.getFirst().id()).join());
            measure("GET /roots", 500, () -> aether.roots().list().join());
            measure("GET /groups", 500, () -> aether.groups().list().join());
            measure("GET /system/statistics", 500, () -> aether.system().statistics().join());
            measure("GET /players", 100, () -> aether.players().list().join());
            measure("GET /system/diagnostics", 10, () -> aether.system().diagnostics().join());
            report("controller memory MB", memory(process));
        } finally {
            process.destroy();
            process.waitFor(20, TimeUnit.SECONDS);
            db.close();
        }
        System.exit(0);
    }

    private static Process controller(int port, TestDatabase db, Path directory) throws Exception {
        var config = db.config();
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-Xmx512m", "-cp", System.getProperty("java.class.path"),
            Controller.class.getName(), String.valueOf(port), config.url(), config.username(), String.valueOf(config.password()), directory.toString());
        builder.environment().put("AETHER_ADMIN_PASSWORD", "correct-horse-battery");
        return builder.redirectErrorStream(true).redirectOutput(directory.resolve("controller.log").toFile()).start();
    }

    private static SimulatedNode nodeOf(List<SimulatedNode> nodes, InstanceView instance) {
        return nodes.stream().filter(n -> n.running.containsKey(instance.id())).findFirst().orElseThrow();
    }

    private static double cpu(Process process) {
        return process.info().totalCpuDuration().orElse(Duration.ZERO).toMillis() / 1000.0;
    }

    private static double memory(Process process) throws Exception {
        return Files.readAllLines(Path.of("/proc/" + process.pid() + "/status")).stream().filter(l -> l.startsWith("VmRSS")).findFirst()
            .map(l -> Double.parseDouble(l.replaceAll("\\D", "")) / 1024).orElse(0.0);
    }

    private static double seconds(long start) {
        return (System.nanoTime() - start) / 1e9;
    }

    /** Eight callers at the same time. */
    private static void measure(String name, int requests, Callable<?> call) throws Exception {
        var times = new ConcurrentLinkedQueue<Double>();
        long start = System.nanoTime();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (var result : pool.invokeAll(java.util.Collections.nCopies(requests, () -> {
                long begin = System.nanoTime();
                call.call();
                return times.add(seconds(begin) * 1000);
            }))) {
                result.get();
            }
        }
        double total = seconds(start);
        var sorted = times.stream().mapToDouble(d -> d).sorted().toArray();
        System.out.printf(java.util.Locale.ROOT, "%-36s median %7.1f ms   p95 %7.1f ms   %7.0f/s%n", name, sorted[sorted.length / 2], sorted[(int) (sorted.length * 0.95)],
            requests / total);
    }

    private static void report(String name, double value) {
        System.out.printf(java.util.Locale.ROOT, "%-36s %.2f%n", name, value);
    }

    private static void until(Callable<Boolean> condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            try {
                if (condition.call()) {
                    return;
                }
            } catch (Exception e) {
                if (System.nanoTime() > deadline) {
                    throw new IllegalStateException("not reached", e);
                }
            }
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("not reached");
            }
            Thread.sleep(100);
        }
    }
}
