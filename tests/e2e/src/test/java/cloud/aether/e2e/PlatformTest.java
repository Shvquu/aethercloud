package cloud.aether.e2e;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceView;
import cloud.aether.cli.Main;
import cloud.aether.common.util.Json;
import cloud.aether.controller.api.ControllerConfig;
import cloud.aether.controller.api.ControllerMain;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import cloud.aether.node.agent.NodeAgent;
import cloud.aether.protocol.Connection;
import cloud.aether.sdk.AetherClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/** The product as an operator uses it: the controller process, a node, the command line client and the SDK. */
@Timeout(180)
class PlatformTest {
    @TempDir(cleanup = CleanupMode.NEVER)
    Path directory;
    private final TestDatabase db = new TestDatabase();
    private ConfigurableApplicationContext controller;
    private NodeAgent node;
    private String url;
    private String error;

    @AfterEach
    void stop() throws Exception {
        if (node != null) {
            node.close();
        }
        controller.close();
        Cluster.killProcesses(directory);
        db.close();
    }

    private String cli(int expected, String input, String... args) {
        var out = new StringWriter();
        var err = new StringWriter();
        int code = Main.run(Map.of("XDG_CONFIG_HOME", directory.resolve("home").toString()), new StringReader(input), new PrintWriter(out), new PrintWriter(err), args);
        error = err.toString();
        assertThat(code).as(String.join(" ", args) + "\n" + out + err).isEqualTo(expected);
        return out.toString();
    }

    private JsonNode json(String... args) {
        var all = java.util.Arrays.copyOf(args, args.length + 1);
        all[args.length] = "--json";
        return Json.mapper().readTree(cli(0, "", all));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    @Test
    void operatesANetworkFromTheCommandLineAndTheSdk() throws Exception {
        int nodePort;
        try (var probe = new ServerSocket(0)) {
            nodePort = probe.getLocalPort();
        }
        controller = ControllerMain.start(new ControllerConfig("e2e", directory.resolve("controller").toString(), null, null, new ControllerConfig.Http(null, -1, null, null),
            new ControllerConfig.Nodes("127.0.0.1", nodePort, "127.0.0.1:" + nodePort, null), db.config(), null, new CoreConfig(10, 20, 5, 1, null), SecurityConfig.defaults()));
        url = "http://127.0.0.1:" + controller.getEnvironment().getProperty("local.server.port");
        var password = Files.readString(directory.resolve("controller/initial-admin-password"));

        // Sign in.
        cli(3, "wrong password\n", "login", "--url", url, "-u", "admin");
        cli(0, password, "login", "--url", url, "-u", "admin");
        assertThat(Files.getPosixFilePermissions(directory.resolve("home/aether/cli.json"))).hasSize(2);
        assertThat(json("status").path("status").path("leader").asBoolean()).isTrue();
        assertThat(json("diagnostics").toString()).contains("No root server is registered");
        var settings = json("version");
        assertThat(settings.path("controller").path("minecraftVersions").toString()).contains("26.3");

        // Join a node with exactly the command the client prints.
        var command = cli(0, "", "root", "register", "eu-1", "--private-address", "127.0.0.1", "--region", "eu", "--ports", "23000-23050").strip();
        assertThat(command).startsWith("sudo aether-node enroll --controller 127.0.0.1:" + nodePort + " --token ");
        var config = Cluster.nodeConfig(directory, "eu-1", Cluster.software(directory), nodePort);
        NodeAgent.enroll(config, "127.0.0.1:" + nodePort, command.substring(command.lastIndexOf(' ') + 1));
        node = new NodeAgent(config, Connection.Options.DEFAULT, () -> { });
        node.start();
        await(() -> json("node", "list").get(0).path("status").asString().equals("ONLINE"));

        var token = json("token", "create", "sdk", "--scope", "*").path("token").asString();
        try (var aether = AetherClient.builder().url(url).token(token).build()) {
            cli(0, "", "settings", "--name", "E2E", "--accept-eula", "--stats-interval", "2");
            assertThat(aether.system().settings().join().eulaAccepted()).isTrue();
            var started = new LinkedBlockingQueue<InstanceView>();
            var ready = new LinkedBlockingQueue<Boolean>();
            aether.events().onConnected(() -> ready.add(true));
            aether.events().on(EventTypes.SERVER_STARTED, InstanceView.class, started::add);
            assertThat(ready.poll(10, TimeUnit.SECONDS)).isTrue();

            // A template, a group that uses it, and a server.
            var files = Files.createDirectories(directory.resolve("template"));
            Files.writeString(files.resolve("motd.txt"), "Welcome to ${aether.name}");
            cli(0, "", "template", "create", "lobby", "--from", files.toString());
            var definition = Files.writeString(directory.resolve("lobby.yml"), """
                name: Lobby
                minecraft-version: "26.3"
                min-servers: 1
                maxServers: 3
                memory: {min: 128, max: 128}
                templates: [lobby]
                stop-timeout-seconds: 10
                """);
            cli(0, "", "group", "apply", definition.toString());
            assertThat(cli(0, "", "group", "export", "Lobby")).contains("maxServers: 3");
            var first = started.poll(60, TimeUnit.SECONDS);
            assertThat(first).isNotNull();
            assertThat(first.state()).isEqualTo(InstanceState.RUNNING);
            assertThat(aether.servers().readFile(first.id(), "motd.txt").join().content()).isEqualTo("Welcome to " + first.name());

            // Console.
            var lines = new CopyOnWriteArrayList<String>();
            aether.events().console(first.name(), lines::addAll);
            await(() -> {
                cli(0, "", "server", "command", first.name(), "hello", "there");
                return lines.contains("unknown command hello there");
            });
            assertThat(cli(0, "", "server", "logs", first.name())).contains("unknown command hello there");

            // Lifecycle from the client, which waits for the outcome.
            cli(0, "", "server", "create", "Lobby");
            assertThat(cli(0, "", "server", "list")).contains("NAME", "Lobby-1", "Lobby-2", "RUNNING", "26.3", "eu-1");
            assertThat(cli(0, "", "server", "list", "--quiet").lines()).containsExactly("Lobby-1", "Lobby-2");
            cli(0, "", "server", "restart", "Lobby-1");
            cli(2, "", "server", "delete", "Lobby-2");
            assertThat(error).contains("--yes");
            cli(0, "", "server", "delete", "Lobby-2", "--yes");

            // A new template version reaches the running server.
            Files.writeString(files.resolve("motd.txt"), "Version two");
            cli(0, "", "template", "upload", "lobby", files.toString(), "--note", "second", "--deploy");
            cli(0, "", "template", "deploy", "lobby");
            await(() -> aether.servers().list("Lobby", null, InstanceState.RUNNING).join().stream()
                .anyMatch(s -> aether.servers().readFile(s.id(), "motd.txt").join().content().equals("Version two")));

            cli(0, "", "monitor", "--once");
            cli(0, "", "metrics", "--range", "1h");
            assertThat(cli(0, "", "metrics", "--prometheus")).contains("aether_root_up{root=\"eu-1\"} 1.0");
            cli(1, "", "server", "info", "Nobody");
            assertThat(error).contains("Nobody");
            cli(0, "", "group", "delete", "Lobby", "--force", "--yes");
            await(() -> aether.servers().list().join().isEmpty());
        }
        cli(0, "", "logout");
        cli(3, "", "server", "list");
    }
}
