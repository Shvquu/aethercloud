package cloud.aether.e2e;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootRequest;
import cloud.aether.api.model.TemplateRequest;
import cloud.aether.cloudflare.FakeCloudflare;
import cloud.aether.common.util.Json;
import cloud.aether.controller.api.ControllerConfig;
import cloud.aether.controller.api.ControllerMain;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.node.agent.NodeAgent;
import cloud.aether.protocol.Connection;
import cloud.aether.sdk.AetherClient;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * A complete installation for the browser tests of the dashboard and for working on it: a controller, two nodes, two proxies and
 * several servers. Everything is real except the Minecraft servers, which are {@link FakeServer}s, and Cloudflare, which is a
 * {@link FakeCloudflare} with the zone example.com. It runs until it is stopped.
 *
 * <p>Arguments: HTTP port, directory of the built dashboard, directory of the controller modules. The password of {@code admin} comes from {@code AETHER_ADMIN_PASSWORD}.
 */
public final class Stack {
    private Stack() {
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        var directory = Files.createTempDirectory("aether-stack");
        var db = new TestDatabase();
        int nodePort = port + 1;
        var controller = ControllerMain.start(new ControllerConfig("controller-1", directory.resolve("controller").toString(), args[1], args[2],
            new ControllerConfig.Http("127.0.0.1", port, null, null), new ControllerConfig.Nodes("127.0.0.1", nodePort, "127.0.0.1:" + nodePort, null),
            db.config(), null, new CoreConfig(10, 20, 5, 1, null), SecurityConfig.defaults()));
        var url = "http://127.0.0.1:" + port;
        String session;
        try (var login = AetherClient.builder().url(url).build()) {
            session = login.accounts().login("admin", System.getenv("AETHER_ADMIN_PASSWORD")).join().token();
        }
        var cloudflare = new FakeCloudflare("example.com", "example.net");
        cloudflare.add("example.com", "A", "example.com", "198.51.100.20", "Website");
        cloudflare.add("example.com", "TXT", "example.com", "\"v=spf1 -all\"", "");
        cloudflare.add("example.com", "A", "play.example.com", "198.51.100.7", "old server");
        var software = Cluster.software(directory);
        var aether = AetherClient.builder().url(url).token(session).build();
        module(aether, cloudflare);
        aether.system().updateSettings(new NetworkSettings("Example Network", true, 2)).join();
        node(aether, directory, software, nodePort, "fra-1", "203.0.113.10", "eu-central", 50.1, 8.7, 0);
        node(aether, directory, software, nodePort, "ash-1", "203.0.113.20", "us-east", 39.0, -77.5, 1);
        await(() -> online(aether, 2));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            controller.close();
            cloudflare.close();
            Cluster.killProcesses(directory);
            db.close();
        }));

        aether.templates().create(Json.read("{\"name\":\"lobby\",\"scope\":\"GROUP\",\"storage\":\"CENTRAL\",\"description\":\"Spawn world and hub plugins\"}",
            TemplateRequest.class)).join();
        aether.templates().upload("lobby", archive(directory.resolve("lobby.zip")), "First version").join();
        aether.groups().create(group("""
            {"name":"Lobby","type":"PAPER","minecraftVersion":"26.3","minServers":2,"maxServers":4,"memory":{"min":128,"max":256},"templates":["lobby"],
             "resources":{"ramLimit":512,"cpuLimit":1,"diskMb":64},"routing":{"initial":true,"priority":10},"description":"Where everyone starts"}""")).join();
        aether.groups().create(group("""
            {"name":"Survival","type":"PAPER","minecraftVersion":"1.21.11","minServers":1,"maxServers":1,"memory":{"min":128,"max":512},"persistent":true,
             "resources":{"ramLimit":1024,"cpuLimit":2,"diskMb":128},"routing":{"fallbackGroups":["Lobby"]}}""")).join();
        aether.groups().create(group("""
            {"name":"BedWars","type":"PURPUR","minecraftVersion":"1.21.8","minServers":1,"maxServers":5,"memory":{"min":128,"max":256},
             "resources":{"ramLimit":512,"cpuLimit":1,"diskMb":64},"scaling":{"enabled":true,"maxPlayers":16},"routing":{"fallbackGroups":["Lobby"]}}""")).join();
        aether.proxyGroups().create(group("""
            {"name":"Proxy","type":"VELOCITY","minecraftVersion":"latest","minServers":2,"maxServers":4,"memory":{"min":128,"max":256},
             "resources":{"ramLimit":384,"cpuLimit":1,"diskMb":64}}""")).join();
        await(() -> running(aether.servers().list().join(), 4) && running(aether.proxies().list().join(), 2));

        var proxies = aether.proxies().list().join();
        var servers = aether.servers().list().join().stream().filter(s -> !s.group().equals("BedWars")).toList();
        var names = List.of("Mira", "Jonas_K", "PixelFox", "Tariq", "blockwise", "Noor", "Sven42", "Aiko", "redstoner", "Lena", "Okafor", "zkraft");
        for (int i = 0; i < names.size(); i++) {
            var proxy = proxies.get(i % proxies.size());
            var server = servers.get(i % servers.size());
            aether.servers().command(server.id(), "join " + names.get(i)).join();
            aether.proxies().command(proxy.id(), "join " + names.get(i) + " " + server.name()).join();
        }
        await(() -> aether.players().list().join().size() == names.size());
        System.out.println("The stack is ready at " + url);
        Files.writeString(directory.resolve("controller/ready"), "");
        Thread.sleep(Long.MAX_VALUE);
    }

    private static void node(AetherClient aether, Path directory, Path software, int port, String name, String address, String region, double latitude, double longitude,
                             int index) throws Exception {
        int first = 11000 + index * 100;
        var enrollment = aether.roots().register(new RootRequest(name, null, address, "127.0.0.1", null, region, latitude, longitude, List.of("nvme"), null, null, null,
            new RootLimits(1, 1, 64, 50, first, first + 99))).join();
        var config = Cluster.nodeConfig(directory, name, software, port);
        NodeAgent.enroll(config, "127.0.0.1:" + port, enrollment.token());
        var agent = new NodeAgent(config, Connection.Options.DEFAULT, () -> { });
        agent.start();
    }

    /** Turns the Cloudflare module on, connected to the stand-in. */
    static void module(AetherClient aether, FakeCloudflare cloudflare) {
        aether.modules().configure("cloudflare", Map.of("apiUrl", cloudflare.apiUrl(), "resolverUrl", cloudflare.resolverUrl(), "spectrum", true,
            "healthIntervalSeconds", 30)).join();
        aether.modules().enable("cloudflare").join();
        aether.modules().call("cloudflare", "POST", "/accounts", Map.of("name", "Example", "token", FakeCloudflare.TOKEN)).join();
    }

    private static GroupSpec group(String json) {
        return Json.read(json, GroupSpec.class);
    }

    private static Path archive(Path target) throws Exception {
        try (var zip = new ZipOutputStream(Files.newOutputStream(target))) {
            zip.putNextEntry(new ZipEntry("motd.txt"));
            zip.write("Welcome to ${aether.name}\n".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("plugins/Hub/config.yml"));
            zip.write("spawn:\n  world: world\n  y: 64\n".getBytes(StandardCharsets.UTF_8));
        }
        return target;
    }

    /** Whether that many nodes are connected. Groups that are created earlier share the roots that happen to be there. */
    static boolean online(AetherClient aether, int count) {
        return aether.roots().list().join().stream().filter(r -> r.status() == NodeStatus.ONLINE).count() == count;
    }

    private static boolean running(List<InstanceView> instances, int count) {
        return instances.stream().filter(i -> i.state() == InstanceState.RUNNING).count() == count;
    }

    private static void await(Supplier<Boolean> condition) throws InterruptedException {
        for (int i = 0; !condition.get(); i++) {
            if (i > 1200) {
                throw new IllegalStateException("The stack did not start");
            }
            Thread.sleep(100);
        }
    }
}
