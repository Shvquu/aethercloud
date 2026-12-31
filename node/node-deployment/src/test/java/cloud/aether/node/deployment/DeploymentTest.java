package cloud.aether.node.deployment;

import cloud.aether.api.model.TemplateView.TemplateStorage;
import cloud.aether.common.AetherException;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.node.process.JavaRuntimes;
import cloud.aether.protocol.message.NodeMessages.StartInstance;
import cloud.aether.protocol.message.NodeMessages.TemplateChunk;
import cloud.aether.protocol.message.NodeMessages.TemplateLayer;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeploymentTest {
    /** Stands in for a Paperclip jar: creates a file in the shared library directory when it only has to patch. */
    public static final class FakePaperclip {
        public static void main(String[] args) throws Exception {
            if (Boolean.getBoolean("paperclip.patchonly")) {
                Files.writeString(Path.of(System.getProperty("bundlerRepoDir"), "patched"), "yes");
                return;
            }
            System.exit(1);
        }
    }

    @TempDir
    Path directory;
    private HttpServer http;
    private final Map<String, byte[]> responses = new ConcurrentHashMap<>();
    private final AtomicInteger downloads = new AtomicInteger();
    private volatile String userAgent;

    @BeforeEach
    void start() throws Exception {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", exchange -> {
            userAgent = exchange.getRequestHeaders().getFirst("User-Agent");
            var body = responses.get(exchange.getRequestURI().getPath());
            if (exchange.getRequestURI().getPath().endsWith(".jar")) {
                downloads.incrementAndGet();
            }
            exchange.sendResponseHeaders(body == null ? 404 : 200, body == null ? -1 : body.length);
            try (var out = exchange.getResponseBody()) {
                if (body != null) {
                    out.write(body);
                }
            }
        });
        http.start();
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    private String url() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    private static byte[] jar() throws Exception {
        var out = new ByteArrayOutputStream();
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Main-Class", FakePaperclip.class.getName());
        try (var jar = new JarOutputStream(out, manifest)) {
            var name = FakePaperclip.class.getName().replace('.', '/') + ".class";
            jar.putNextEntry(new JarEntry(name));
            try (var in = DeploymentTest.class.getClassLoader().getResourceAsStream(name)) {
                in.transferTo(jar);
            }
        }
        return out.toByteArray();
    }

    private void publish(String project, String version, int build, String channel, byte[] jar) {
        var path = "/" + project + "-" + build + ".jar";
        responses.put(path, jar);
        responses.put("/projects/" + project + "/versions/" + version + "/builds", ("""
            [{"id":%d,"channel":"%s","downloads":{"server:default":{"name":"x.jar","checksums":{"sha256":"%s"},"url":"%s"}}},
             {"id":%d,"channel":"ALPHA","downloads":{"server:default":{"name":"x.jar","checksums":{"sha256":"00"},"url":"%s/none"}}}]
            """.formatted(build, channel, Hashing.sha256Hex(jar), url() + path, build + 1, url())).getBytes(StandardCharsets.UTF_8));
    }

    private SoftwareRepository repository() {
        return new SoftwareRepository(new SoftwareConfig(url(), url() + "/purpur-api", "admin@example.net", false, null), directory.resolve("software"),
            JavaRuntimes.discover(List.of()));
    }

    @Test
    void downloadsTheNewestStableBuildOnceAndPreparesIt() throws Exception {
        publish("paper", "1.21.11", 7, "STABLE", jar());
        var software = repository().resolve(SoftwareType.PAPER, "1.21.11", null);
        assertThat(software.jar().getFileName()).hasToString("paper-1.21.11-7.jar");
        assertThat(software.javaVersion()).isEqualTo(21);
        assertThat(userAgent).startsWith("AETHER-CloudSystem/").endsWith("(admin@example.net)");
        var runtime = Path.of(software.jvmArguments().getFirst().substring("-DbundlerRepoDir=".length()));
        assertThat(runtime.resolve("patched")).hasContent("yes");
        repository().resolve(SoftwareType.PAPER, "1.21.11", null);
        assertThat(downloads).hasValue(1);
        http.stop(0);
        assertThat(repository().resolve(SoftwareType.PAPER, "1.21.11", null).jar()).as("cache while offline").isEqualTo(software.jar());
    }

    @Test
    void refusesUnstableTamperedAndUnknownBuilds() throws Exception {
        publish("paper", "26.3", 3, "BETA", jar());
        assertThatThrownBy(() -> repository().resolve(SoftwareType.PAPER, "26.3", null)).hasMessageContaining("no stable build");
        assertThatThrownBy(() -> repository().resolve(SoftwareType.PAPER, "26.3", 99)).isInstanceOf(AetherException.class);
        publish("paper", "1.21.4", 1, "STABLE", jar());
        responses.put("/paper-1.jar", "tampered".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> repository().resolve(SoftwareType.PAPER, "1.21.4", null)).hasMessageContaining("SHA-256 mismatch");
        assertThat(directory.resolve("software/paper/1.21.4-1/paper-1.21.4-1.jar")).doesNotExist();
    }

    @Test
    void findsTheLatestVelocityAndPurpur() throws Exception {
        responses.put("/projects/velocity/versions", "{\"versions\":[{\"version\":{\"id\":\"4.4.1\"}},{\"version\":{\"id\":\"4.4.0\"}}]}".getBytes(StandardCharsets.UTF_8));
        publish("velocity", "4.4.0", 12, "STABLE", jar());
        var velocity = repository().resolve(SoftwareType.VELOCITY, "latest", null);
        assertThat(velocity.version()).as("4.4.1 has no builds yet").isEqualTo("4.4.0");
        assertThat(velocity.javaVersion()).isEqualTo(25);
        responses.put("/purpur-api/purpur/1.21.8", "{\"builds\":{\"latest\":\"55\"}}".getBytes(StandardCharsets.UTF_8));
        var md5 = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("MD5").digest(jar()));
        responses.put("/purpur-api/purpur/1.21.8/55", ("{\"result\":\"SUCCESS\",\"md5\":\"" + md5 + "\"}").getBytes(StandardCharsets.UTF_8));
        responses.put("/purpur-api/purpur/1.21.8/55/download", jar());
        assertThat(repository().resolve(SoftwareType.PURPUR, "1.21.8", null).jar()).exists();
    }

    // ---- instance directories ------------------------------------------------------------------------------------

    private final Map<String, byte[]> central = new HashMap<>();

    private InstanceFiles files() throws Exception {
        var plugins = Files.createDirectories(directory.resolve("plugins"));
        Files.writeString(plugins.resolve("aether-bridge.jar"), "bridge");
        Files.writeString(plugins.resolve("aether-proxy.jar"), "proxy");
        return new InstanceFiles(new TemplateStore(directory.resolve("cache"), directory.resolve("templates"), new Downloads("test"), fetch -> {
            var data = central.get(fetch.template());
            int end = (int) Math.min(data.length, fetch.offset() + 10);
            return new TemplateChunk(Base64.getEncoder().encodeToString(Arrays.copyOfRange(data, (int) fetch.offset(), end)), end == data.length);
        }), plugins);
    }

    private static byte[] zip(String... files) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            for (int i = 0; i < files.length; i += 2) {
                zip.putNextEntry(new ZipEntry(files[i]));
                zip.write(files[i + 1].getBytes(StandardCharsets.UTF_8));
            }
        }
        return out.toByteArray();
    }

    private TemplateLayer layer(String name, int version, List<String> exclusions, String... files) throws Exception {
        central.put(name, zip(files));
        return new TemplateLayer(name, TemplateStorage.CENTRAL, version, Hashing.sha256Hex(central.get(name)), null, exclusions);
    }

    private static StartInstance start(SoftwareType type, boolean persistent, Map<String, String> properties, TemplateLayer... layers) {
        return new StartInstance("srv_1", "Lobby-1", "Lobby", type, "26.3", null, 30001, "0.0.0.0", 512, 1024, 2, 80, persistent, false, List.of(layers),
            List.of(), properties, Map.of("greeting", "Hi"), "s3cret", true, 60, 30);
    }

    @Test
    void layersTemplatesAndConfiguresTheServer() throws Exception {
        var base = layer("base", 1, List.of("secret/**", "*.bak"), "server.properties", "motd=${greeting} from ${aether.name} ${unknown}\nserver-port=1\n",
            "secret/key.txt", "x", "old.bak", "x", "plugins/Essentials/config.yml", "a: 1\n");
        var lobby = layer("lobby", 3, List.of(), "plugins/Essentials/config.yml", "a: 2\n", "config/paper-global.yml", "proxies:\n  proxy-protocol: false\n");
        var target = directory.resolve("srv_1");
        files().prepare(start(SoftwareType.PAPER, false, Map.of("view-distance", "6"), base, lobby), "eu-1", target);
        assertThat(Files.readString(target.resolve("server.properties"))).contains("motd=Hi from Lobby-1 ${unknown}", "server-port=30001", "view-distance=6",
            "online-mode=false", "max-players=80");
        assertThat(target.resolve("plugins/Essentials/config.yml")).hasContent("a: 2");
        assertThat(target.resolve("secret")).doesNotExist();
        assertThat(target.resolve("old.bak")).doesNotExist();
        assertThat(target.resolve("plugins/aether-bridge.jar")).hasContent("bridge");
        assertThat(target.resolve("eula.txt")).content().contains("eula=true");
        assertThat(target.resolve("config/paper-global.yml")).content().contains("proxy-protocol: false", "enabled: true", "s3cret");
        assertThat(target.resolve("bukkit.yml")).content().contains("connection-throttle: -1");
        Files.writeString(target.resolve("world.dat"), "x");
        files().prepare(start(SoftwareType.PAPER, false, Map.of("online-mode", "true"), base), "eu-1", target);
        assertThat(target.resolve("world.dat")).as("dynamic instances start fresh").doesNotExist();
        assertThat(target.resolve("server.properties")).content().contains("online-mode=true");
        assertThat(target.resolve("config/paper-global.yml")).content().contains("enabled: false").doesNotContain("s3cret");
    }

    @Test
    void keepsPersistentDataAndSavesReplacedFiles() throws Exception {
        var target = directory.resolve("srv_1");
        var files = files();
        var first = layer("survival", 1, List.of(), "plugins/x.yml", "v: 1\n");
        files.prepare(start(SoftwareType.PAPER, true, Map.of(), first), "eu-1", target);
        Files.writeString(target.resolve("plugins/x.yml"), "v: edited\n");
        Files.writeString(target.resolve("world.dat"), "blocks");
        files.prepare(start(SoftwareType.PAPER, true, Map.of(), first), "eu-1", target);
        assertThat(target.resolve("plugins/x.yml")).as("an unchanged template does not undo edits").hasContent("v: edited");
        files.prepare(start(SoftwareType.PAPER, true, Map.of(), layer("survival", 2, List.of(), "plugins/x.yml", "v: 2\n")), "eu-1", target);
        assertThat(target.resolve("plugins/x.yml")).hasContent("v: 2");
        assertThat(target.resolve("world.dat")).hasContent("blocks");
        try (var saved = Files.walk(target.resolve(".aether/backups"))) {
            assertThat(saved.filter(Files::isRegularFile)).singleElement().satisfies(f -> assertThat(f).hasContent("v: edited"));
        }
    }

    @Test
    void configuresVelocity() throws Exception {
        var target = directory.resolve("prx_1");
        files().prepare(start(SoftwareType.VELOCITY, false, Map.of("motd", "<green>Hi", "bind", "evil", "advanced.compression-level", "3"),
            layer("proxy", 1, List.of(), "velocity.toml", "config-version = \"2.7\"\nkick-existing-players = true\n")), "eu-1", target);
        assertThat(target.resolve("velocity.toml")).content().contains("bind = \"0.0.0.0:30001\"", "kick-existing-players = true", "motd = \"<green>Hi\"",
            "player-info-forwarding-mode = \"modern\"", "[servers]", "compression-level = 3");
        assertThat(target.resolve("forwarding.secret")).hasContent("s3cret");
        assertThat(target.resolve("plugins/aether-proxy.jar")).exists();
        assertThat(target.resolve("eula.txt")).doesNotExist();
    }

    @Test
    void refusesHarmfulTemplates() throws Exception {
        var evil = layer("evil", 1, List.of(), "../../escape.txt", "x");
        var target = directory.resolve("srv_1");
        assertThatThrownBy(() -> files().prepare(start(SoftwareType.PAPER, false, Map.of(), evil), "eu-1", target)).hasMessageContaining("leaves its directory");
        assertThat(directory.resolve("escape.txt")).doesNotExist();
        var corrupt = new TemplateLayer("evil", TemplateStorage.CENTRAL, 2, "0".repeat(64), null, List.of());
        assertThatThrownBy(() -> files().prepare(start(SoftwareType.PAPER, false, Map.of(), corrupt), "eu-1", target)).hasMessageContaining("checksum mismatch");
        var missing = new TemplateLayer("local", TemplateStorage.NODE_LOCAL, 0, null, null, List.of());
        assertThatThrownBy(() -> files().prepare(start(SoftwareType.PAPER, false, Map.of(), missing), "eu-1", target)).hasMessageContaining("node-local");
    }
}
