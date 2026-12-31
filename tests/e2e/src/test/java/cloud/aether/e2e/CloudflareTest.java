package cloud.aether.e2e;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootRequest;
import cloud.aether.cli.Main;
import cloud.aether.cloudflare.FakeCloudflare;
import cloud.aether.common.util.Json;
import cloud.aether.controller.api.ControllerConfig;
import cloud.aether.controller.api.ControllerMain;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.node.agent.NodeAgent;
import cloud.aether.node.agent.NodeConfig;
import cloud.aether.sdk.AetherClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/** DNS follows the proxies of a real network: the module jar in a real controller, two nodes, and a stand-in for Cloudflare. */
class CloudflareTest {
    private static final String ZONE = "example.com";

    @TempDir
    Path directory;
    private final TestDatabase db = new TestDatabase();
    private final FakeCloudflare cloudflare = new FakeCloudflare(ZONE);
    private final Map<String, NodeAgent> nodes = new HashMap<>();
    private ConfigurableApplicationContext controller;

    @AfterEach
    void stop() throws Exception {
        for (var node : nodes.values()) {
            node.close();
        }
        if (controller != null) {
            controller.close();
        }
        Cluster.killProcesses(directory);
        cloudflare.close();
        db.close();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    @Test
    void dnsFollowsTheProxies() throws Exception {
        int nodePort;
        try (var probe = new ServerSocket(0)) {
            nodePort = probe.getLocalPort();
        }
        controller = ControllerMain.start(new ControllerConfig("dns", directory.resolve("controller").toString(), null, System.getProperty("aether.modules"),
            new ControllerConfig.Http(null, -1, null, null), new ControllerConfig.Nodes("127.0.0.1", nodePort, "127.0.0.1:" + nodePort, null), db.config(), null,
            new CoreConfig(4, 8, 5, 1, null), SecurityConfig.defaults()));
        var url = "http://127.0.0.1:" + controller.getEnvironment().getProperty("local.server.port");
        String session;
        try (var login = AetherClient.builder().url(url).build()) {
            session = login.accounts().login("admin", Files.readString(directory.resolve("controller/initial-admin-password")).strip()).join().token();
        }
        try (var aether = AetherClient.builder().url(url).token(session).build()) {
            Stack.module(aether, cloudflare);
            aether.system().updateSettings(new NetworkSettings("DNS", true, 2)).join();
            var software = Cluster.software(directory);
            for (int i = 1; i <= 2; i++) {
                int first = 27000 + i * 100;
                var enrollment = aether.roots().register(new RootRequest("root-" + i, null, "203.0.113." + i, "127.0.0.1", null, null, null, null, null, null, null, null,
                    new RootLimits(1, 1, 64, 50, first, first + 99))).join();
                var config = Cluster.nodeConfig(directory, "root-" + i, software, nodePort);
                NodeAgent.enroll(config, "127.0.0.1:" + nodePort, enrollment.token());
                start(config, "root-" + i);
            }
            // With only one root online, both proxies would start there and leave together.
            await(() -> Stack.online(aether, 2));
            aether.proxyGroups().create(Json.read("""
                {"name":"Proxy","type":"VELOCITY","minecraftVersion":"latest","minServers":2,"maxServers":2,"memory":{"min":128,"max":128},
                 "resources":{"ramLimit":256,"cpuLimit":1,"diskMb":64},"recovery":{"onRootFailure":"WAIT"}}""", GroupSpec.class)).join();
            await(() -> aether.proxies().list().join().stream().filter(p -> p.state() == InstanceState.RUNNING).count() == 2);
            assertThat(aether.proxies().list().join()).extracting(InstanceView::rootName).doesNotHaveDuplicates();

            var created = aether.modules().call("cloudflare", "POST", "/records", Map.of("zone", ZONE, "name", "play.example.com", "type", "SRV", "proxyGroup", "Proxy",
                "withdrawDelaySeconds", 1)).join();
            assertThat(created.path("status").path("state").asString()).isEqualTo("SYNCED");
            assertThat(cloudflare.records(ZONE)).hasSize(4).contains("A proxy-1.play.example.com " + address(aether, "Proxy-1"), "A proxy-2.play.example.com " + address(aether, "Proxy-2"));

            // A proxy whose root is lost leaves DNS, and returns with the root.
            var lost = aether.proxies().get("Proxy-2").join().rootName();
            nodes.remove(lost).close();
            await(() -> cloudflare.records(ZONE).stream().noneMatch(r -> r.contains("proxy-2")));
            assertThat(cloudflare.records(ZONE)).hasSize(2).anyMatch(r -> r.contains("proxy-1"));
            start(Cluster.nodeConfig(directory, lost, software, nodePort), lost);
            await(() -> cloudflare.records(ZONE).size() == 4);

            // The group replaces a stopped proxy, and DNS follows.
            aether.proxies().stop("Proxy-1").join();
            await(() -> cloudflare.records(ZONE).stream().anyMatch(r -> r.contains("proxy-3")) && cloudflare.records(ZONE).stream().noneMatch(r -> r.contains("proxy-1")));
            assertThat(cloudflare.records(ZONE)).hasSize(4);

            // The command line reaches module endpoints too.
            var out = new StringWriter();
            var policy = Files.writeString(directory.resolve("dashboard.yml"), "zone: example.com\nname: panel.example.com\ntype: A\npurpose: DASHBOARD\nvalues: [203.0.113.9]\n");
            int code = Main.run(Map.of("AETHER_URL", url, "AETHER_TOKEN", session), new StringReader(""), new PrintWriter(out), new PrintWriter(out),
                "module", "call", "cloudflare", "post", "/records", policy.toString());
            assertThat(code).as(out.toString()).isZero();
            assertThat(out.toString()).contains("state: \"SYNCED\"");
            assertThat(cloudflare.records(ZONE)).contains("A panel.example.com 203.0.113.9");

            // Every change is on record, by whom and why, and the token is nowhere to be found.
            var changes = aether.modules().call("cloudflare", "GET", "/changes", null).join();
            assertThat(changes.size()).isGreaterThanOrEqualTo(10);
            assertThat(changes.toString()).contains("\"actor\":\"automatic\"", "\"actor\":\"admin\"").doesNotContain(FakeCloudflare.TOKEN);
            assertThat(aether.modules().call("cloudflare", "GET", "/", null).join().toString()).doesNotContain(FakeCloudflare.TOKEN);
            assertThat(db.database().jdbc().sql("SELECT string_agg(value::text, '') FROM module_data").query(String.class).single()).doesNotContain(FakeCloudflare.TOKEN);
        }
    }

    private void start(NodeConfig config, String name) throws Exception {
        var agent = new NodeAgent(config, Cluster.OPTIONS, () -> { });
        agent.start();
        nodes.put(name, agent);
    }

    private static String address(AetherClient aether, String proxy) {
        return "203.0.113." + aether.proxies().get(proxy).join().rootName().substring("root-".length());
    }
}
