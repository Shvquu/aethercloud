package cloud.aether.controller.api;

import cloud.aether.common.util.Json;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.controller.security.SecurityConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The HTTP and WebSocket API of a real controller process, without nodes. */
class ApiTest {
    private static final String GROUP = "{\"name\":\"%s\",\"minecraftVersion\":\"26.3\",\"minServers\":0,\"maxServers\":2}";

    @TempDir
    static Path directory;
    private static TestDatabase db;
    private static ConfigurableApplicationContext app;
    private static String url;
    private static String admin;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @BeforeAll
    static void start() throws Exception {
        db = new TestDatabase();
        var dashboard = Files.createDirectories(directory.resolve("dashboard/servers")).getParent();
        Files.writeString(dashboard.resolve("index.html"), "<html><script>go()</script><script src=\"/a.js\"></script></html>");
        Files.writeString(dashboard.resolve("servers/index.html"), "servers");
        Files.writeString(directory.resolve("secret.txt"), "secret");
        moduleJar(Files.createDirectories(directory.resolve("modules")).resolve("test.jar"));
        app = ControllerMain.start(new ControllerConfig("test", directory.resolve("data").toString(), dashboard.toString(), directory.resolve("modules").toString(),
            new ControllerConfig.Http(null, -1, null, null), new ControllerConfig.Nodes("127.0.0.1", -1, "127.0.0.1:7420", null), db.config(), null,
            CoreConfig.defaults(), new SecurityConfig(0, 0, 5000, 100, null, null)));
        url = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port");
        var password = Files.readString(directory.resolve("data/initial-admin-password")).strip();
        admin = login("admin", password);
    }

    private static void moduleJar(Path target) throws Exception {
        try (var jar = new JarOutputStream(Files.newOutputStream(target))) {
            jar.putNextEntry(new JarEntry("META-INF/aether-module.json"));
            jar.write("""
                {"id":"hello","name":"Hello","version":"1.0","description":"Test","main":"cloud.aether.controller.api.HelloModule","apiVersion":1,
                 "permissions":["modules.hello.read","modules.hello.write"],"secrets":["password"]}""".getBytes(StandardCharsets.UTF_8));
            for (var name : List.of("HelloModule")) {
                var file = "cloud/aether/controller/api/" + name + ".class";
                jar.putNextEntry(new JarEntry(file));
                try (var in = ApiTest.class.getClassLoader().getResourceAsStream(file)) {
                    in.transferTo(jar);
                }
            }
        }
    }

    @AfterAll
    static void stop() {
        app.close();
        db.close();
    }

    record Answer(int status, JsonNode body, HttpResponse<String> raw) {
        String text(String field) {
            return body.path(field).asString();
        }
    }

    private static Answer send(HttpRequest.Builder request) throws Exception {
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        var json = response.headers().firstValue("Content-Type").orElse("").startsWith("application/json");
        return new Answer(response.statusCode(), json ? Json.mapper().readTree(response.body()) : null, response);
    }

    private static Answer call(String token, String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url + "/api/v1" + path))
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return send(request);
    }

    private static String login(String username, String password) throws Exception {
        var answer = call(null, "POST", "/auth/login", "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
        assertThat(answer.status()).isEqualTo(200);
        return answer.text("token");
    }

    private static String token(String... scopes) throws Exception {
        var answer = call(admin, "POST", "/tokens", "{\"name\":\"t\",\"scopes\":" + Json.write(List.of(scopes)) + "}");
        assertThat(answer.status()).as(answer.raw().body()).isEqualTo(201);
        return answer.text("token");
    }

    // ---- access --------------------------------------------------------------------------------------------------

    @Test
    void everyEndpointDeclaresAnAccessRule() {
        app.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class).getHandlerMethods().forEach((mapping, method) -> {
            if (method.getBeanType().getPackageName().startsWith("cloud.aether")) {
                assertThat(method.hasMethodAnnotation(RequirePermission.class) ^ method.hasMethodAnnotation(Access.class)).as(mapping.toString()).isTrue();
            }
        });
    }

    @Test
    void everyEndpointAndEventIsDocumented() throws Exception {
        var documentation = Files.readString(Path.of("../../documentation/API.md"));
        app.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class).getHandlerMethods().forEach((mapping, method) -> {
            if (method.getBeanType().getPackageName().startsWith("cloud.aether")) {
                for (var path : mapping.getPatternValues()) {
                    var local = path.substring("/api/v1".length());
                    var methods = mapping.getMethodsCondition().getMethods();
                    if (methods.isEmpty()) {
                        assertThat(documentation).contains("`" + local + "`");
                    }
                    methods.forEach(verb -> assertThat(documentation).contains("`" + verb + " " + local + "`"));
                }
            }
        });
        for (var field : cloud.aether.api.model.EventTypes.class.getFields()) {
            assertThat(documentation).contains("| `" + field.get(null) + "` |");
        }
        cloud.aether.api.model.Permissions.CORE.forEach(permission -> assertThat(documentation).contains("`" + permission + "`"));
        for (var code : cloud.aether.common.ErrorCode.values()) {
            assertThat(documentation).contains("| `" + code + "` | " + code.httpStatus() + " |");
        }
    }

    @Test
    void nothingIsReadableWithoutSignIn() throws Exception {
        for (var path : List.of("/system/status", "/roots", "/servers", "/users", "/tokens", "/audit", "/system/metrics", "/modules/hello/api/greeting", "/unknown")) {
            assertThat(call(null, "GET", path, null).status()).as(path).isIn(401, 404);
        }
        assertThat(call(null, "GET", "/roots", null).text("code")).isEqualTo("UNAUTHENTICATED");
        assertThat(call("aeth_wrong", "GET", "/system/health", null).status()).isEqualTo(401);
        assertThat(call(null, "GET", "/system/health", null).text("status")).isEqualTo("UP");
        assertThat(call(null, "POST", "/auth/login", "{\"username\":\"admin\",\"password\":\"wrong\"}").status()).isEqualTo(401);
    }

    @Test
    void refusesOversizedBodiesAndTreatsEncodedPathsLikePlainOnes() throws Exception {
        var login = call(null, "POST", "/auth/login", "{\"username\":\"admin\",\"password\":\"" + "x".repeat(20_000) + "\"}");
        assertThat(login.status()).isEqualTo(400);
        assertThat(login.text("message")).contains("larger than 16 KiB");
        assertThat(call(admin, "POST", "/groups", "{\"name\":\"" + "x".repeat(9 << 20) + "\"}").text("message")).contains("larger than");
        for (var path : List.of("/%61pi/v1/roots", "/api/v1/%72oots", "/api/v1/roots;x=1", "/api;x/v1/roots")) {
            assertThat(send(HttpRequest.newBuilder(URI.create(url + path))).status()).as(path).isIn(400, 401, 404);
        }
        assertThat(send(HttpRequest.newBuilder(URI.create(url + "/%61pi/v1/roots")).header("Authorization", "Bearer " + admin)).raw().headers()
            .firstValue("Cache-Control")).contains("no-store");
    }

    @Test
    void browsersUseACookieAndNeedTheHeaderForChanges() throws Exception {
        call(admin, "POST", "/users", "{\"username\":\"browser\",\"password\":\"long enough password 1\",\"roles\":[\"administrator\"]}");
        var login = send(HttpRequest.newBuilder(URI.create(url + "/api/v1/auth/login")).header("Content-Type", "application/json").header("X-Aether-Client", "dashboard")
            .POST(HttpRequest.BodyPublishers.ofString("{\"username\":\"browser\",\"password\":\"long enough password 1\"}")));
        assertThat(login.body().path("token").isMissingNode() || login.body().path("token").isNull()).isTrue();
        var cookie = login.raw().headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(cookie).contains("HttpOnly", "Secure", "SameSite=Strict");
        var pair = cookie.substring(0, cookie.indexOf(';'));
        var base = URI.create(url + "/api/v1/auth/logout");
        assertThat(send(HttpRequest.newBuilder(URI.create(url + "/api/v1/auth/me")).header("Cookie", pair)).text("username")).isEqualTo("browser");
        assertThat(send(HttpRequest.newBuilder(base).header("Cookie", pair).POST(HttpRequest.BodyPublishers.noBody())).status()).isEqualTo(403);
        assertThat(send(HttpRequest.newBuilder(base).header("Cookie", pair).header("X-Aether-Client", "dashboard").POST(HttpRequest.BodyPublishers.noBody())).status())
            .isEqualTo(204);
        assertThat(send(HttpRequest.newBuilder(URI.create(url + "/api/v1/auth/me")).header("Cookie", pair)).status()).isEqualTo(401);
    }

    @Test
    void tokensAreLimitedToTheirScopesAndEndWhenRevoked() throws Exception {
        var reader = token("groups.read");
        assertThat(call(reader, "GET", "/groups", null).status()).isEqualTo(200);
        assertThat(call(reader, "POST", "/groups", GROUP.formatted("Nope")).status()).isEqualTo(403);
        assertThat(call(reader, "GET", "/roots", null).text("code")).isEqualTo("FORBIDDEN");
        var id = call(admin, "GET", "/tokens", null).body().valueStream().filter(t -> t.path("scopes").toString().contains("groups.read")).findFirst().orElseThrow()
            .path("id").asString();
        assertThat(call(admin, "GET", "/tokens", null).raw().body()).doesNotContain(reader);
        assertThat(call(admin, "DELETE", "/tokens/" + id, null).status()).isEqualTo(204);
        assertThat(call(reader, "GET", "/groups", null).status()).isEqualTo(401);
    }

    // ---- resources -----------------------------------------------------------------------------------------------

    @Test
    void managesRootsAndGroups() throws Exception {
        var created = call(admin, "POST", "/roots", "{\"name\":\"eu-1\",\"address\":\"10.0.0.1\",\"region\":\"eu\"}");
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.text("token")).isNotBlank();
        assertThat(call(admin, "POST", "/roots/eu-1/maintenance", null).text("state")).isEqualTo("MAINTENANCE");
        assertThat(call(admin, "POST", "/roots/eu-1/maintenance", "{\"enabled\":false}").text("state")).isEqualTo("ENABLED");
        assertThat(call(admin, "GET", "/roots?region=EU", null).body()).hasSize(1);
        assertThat(call(admin, "GET", "/roots?region=us", null).body()).isEmpty();
        assertThat(call(admin, "GET", "/nodes", null).status()).isEqualTo(200);
        assertThat(call(admin, "POST", "/nodes", "{\"name\":\"us-1\"}").text("token")).isNotBlank();
        var node = call(admin, "GET", "/nodes", null).body().valueStream().filter(n -> n.toString().contains("us-1")).findFirst().orElseThrow().path("id").asString();
        assertThat(call(admin, "DELETE", "/nodes/" + node, null).status()).isEqualTo(204);
        assertThat(call(admin, "GET", "/roots/us-1", null).status()).isEqualTo(404);
        assertThat(call(admin, "POST", "/proxy-groups", "{\"name\":\"Proxy\",\"type\":\"VELOCITY\"}").status()).isEqualTo(201);
        assertThat(call(admin, "GET", "/proxy-groups/Proxy/endpoints?region=eu", null).body()).isEmpty();
        assertThat(call(admin, "GET", "/proxy-groups/Proxy/endpoints?strategy=nonsense", null).status()).isEqualTo(400);
        assertThat(call(admin, "GET", "/roots/eu-1/statistics?range=nonsense", null).status()).isEqualTo(400);
        assertThat(call(admin, "POST", "/groups", GROUP.formatted("Lobby")).status()).isEqualTo(201);
        assertThat(call(admin, "POST", "/groups", GROUP.formatted("Lobby")).status()).isEqualTo(409);
        assertThat(call(admin, "GET", "/proxy-groups/Lobby", null).status()).isEqualTo(404);
        var bad = call(admin, "POST", "/groups", "{\"name\":\"X\",\"minServers\":\"many\"}");
        assertThat(bad.status()).isEqualTo(400);
        assertThat(bad.text("message")).contains("minServers").doesNotContain("cloud.aether");
        assertThat(call(admin, "POST", "/groups", "not json").status()).isEqualTo(400);
        var server = call(admin, "POST", "/servers", "{\"group\":\"Lobby\",\"start\":false}");
        assertThat(server.status()).as(server.raw().body()).isEqualTo(201);
        assertThat(call(admin, "GET", "/servers/" + server.body().get(0).path("name").asString(), null).text("group")).isEqualTo("Lobby");
        assertThat(call(admin, "GET", "/servers?group=lobby", null).body()).hasSize(1);
        assertThat(call(admin, "GET", "/servers/nope", null).status()).isEqualTo(404);
        assertThat(call(admin, "DELETE", "/roots/eu-1", null).status()).isEqualTo(204);
        var audit = call(admin, "GET", "/audit?limit=200", null).body().path("items");
        assertThat(audit.valueStream().map(e -> e.path("action").asString())).contains("POST /roots", "POST /roots/{id}/maintenance", "DELETE /roots/{id}");
        assertThat(audit.toString()).doesNotContain(created.text("token"));
    }

    @Test
    void changesSingleSettingsOfGroups() throws Exception {
        call(admin, "POST", "/groups", GROUP.formatted("Patched"));
        var changed = call(admin, "PATCH", "/groups/Patched", "{\"maxServers\":7,\"variables\":{\"a\":\"1\"},\"pluginPermissions\":[\"players.*\"]}");
        assertThat(changed.status()).as(changed.raw().body()).isEqualTo(200);
        assertThat(changed.body().path("maxServers").asInt()).isEqualTo(7);
        assertThat(changed.text("minecraftVersion")).isEqualTo("26.3");
        assertThat(call(admin, "PATCH", "/groups/Patched", "{\"variables\":{\"a\":null}}").body().path("variables")).isEmpty();
        assertThat(call(admin, "PATCH", "/groups/Patched", "{\"maxServers\":\"many\"}").status()).isEqualTo(400);
        assertThat(call(admin, "PATCH", "/groups/Patched", "{\"name\":\"Other\"}").status()).isEqualTo(400);
        assertThat(call(admin, "PATCH", "/groups/nope", "{}").status()).isEqualTo(404);
        assertThat(call(admin, "PATCH", "/proxies/groups/Patched", "{}").status()).isIn(404, 405);
        // Whoever cannot kick players cannot let plugins do it for them. What the group allows already is not theirs.
        var editor = token("groups.read", "groups.write");
        assertThat(call(editor, "PATCH", "/groups/Patched", "{\"maxServers\":8}").status()).isEqualTo(200);
        var refused = call(editor, "PATCH", "/groups/Patched", "{\"pluginPermissions\":[\"instances.console\"]}");
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.text("message")).contains("instances.console");
        assertThat(call(editor, "POST", "/groups", GROUP.formatted("Sly").replace("}", ",\"pluginPermissions\":[\"*\"]}")).status()).isEqualTo(403);
        assertThat(call(editor, "PUT", "/groups/Patched", GROUP.formatted("Patched").replace("}", ",\"pluginPermissions\":[\"*\"]}")).status()).isEqualTo(403);
        assertThat(call(token("groups.read"), "PATCH", "/groups/Patched", "{}").status()).isEqualTo(403);
    }

    @Test
    void writesToPlayers() throws Exception {
        assertThat(call(admin, "POST", "/players/broadcast", "{\"message\":{\"chat\":\"Hello\"}}").body().path("players").asInt(-1)).isZero();
        assertThat(call(admin, "POST", "/players/broadcast", "{\"message\":{}}").status()).isEqualTo(400);
        assertThat(call(admin, "POST", "/players/broadcast", "{}").status()).isEqualTo(400);
        assertThat(call(admin, "POST", "/players/broadcast", "{\"message\":{\"chat\":\"x\"},\"group\":\"nope\"}").status()).isEqualTo(404);
        assertThat(call(admin, "POST", "/players/broadcast", "{\"message\":{\"chat\":\"x\"},\"group\":\"a\",\"server\":\"b\"}").status()).isEqualTo(400);
        assertThat(call(admin, "POST", "/players/Alex/message", "{\"chat\":\"Hello\"}").status()).isEqualTo(404);
        assertThat(call(admin, "POST", "/players/Alex/send", "{}").status()).isEqualTo(400);
        assertThat(call(token("players.read"), "POST", "/players/broadcast", "{\"message\":{\"chat\":\"Hello\"}}").status()).isEqualTo(403);
    }

    @Test
    void protectsBackups() throws Exception {
        assertThat(call(admin, "POST", "/groups", "{\"name\":\"World\",\"minecraftVersion\":\"26.3\",\"persistent\":true}").status()).isEqualTo(201);
        assertThat(call(admin, "POST", "/servers", "{\"group\":\"World\",\"start\":false}").status()).isEqualTo(201);
        assertThat(call(admin, "GET", "/servers/World-1/backups", null).body()).isEmpty();
        var refused = call(admin, "POST", "/servers/World-1/backups", null);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.text("message")).contains("never been started");
        assertThat(call(admin, "GET", "/backups/nope", null).status()).isEqualTo(404);
        assertThat(call(admin, "POST", "/backups/nope/restore", null).status()).isEqualTo(404);
        assertThat(call(admin, "DELETE", "/backups/nope", null).status()).isEqualTo(404);
        // Who may start and stop servers may not replace their files.
        var operator = token("instances.read", "instances.write", "instances.files");
        assertThat(call(operator, "GET", "/backups", null).status()).isEqualTo(200);
        for (var path : List.of("/servers/World-1/backups", "/backups/nope/restore")) {
            assertThat(call(operator, "POST", path, null).status()).as(path).isEqualTo(403);
        }
        assertThat(call(operator, "DELETE", "/backups/nope", null).status()).isEqualTo(403);
        assertThat(call(admin, "DELETE", "/groups/World?force=true", null).status()).isEqualTo(204);
    }

    @Test
    void uploadsAndDownloadsTemplates() throws Exception {
        call(admin, "POST", "/templates", "{\"name\":\"base\"}");
        var zip = new ByteArrayOutputStream();
        try (var out = new ZipOutputStream(zip)) {
            out.putNextEntry(new ZipEntry("server.properties"));
            out.write("motd=hi".getBytes(StandardCharsets.UTF_8));
        }
        var upload = send(HttpRequest.newBuilder(URI.create(url + "/api/v1/templates/base/versions?note=first")).header("Authorization", "Bearer " + admin)
            .header("Content-Type", "application/zip").POST(HttpRequest.BodyPublishers.ofByteArray(zip.toByteArray())));
        assertThat(upload.status()).as(upload.raw().body()).isEqualTo(201);
        assertThat(upload.body().path("activeVersion").asInt()).isEqualTo(1);
        var download = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/api/v1/templates/base/versions/1/archive")).header("Authorization", "Bearer " + admin).build(),
            HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.body()).startsWith('P', 'K');
        assertThat(call(admin, "GET", "/templates/base/versions/9/archive", null).status()).isEqualTo(404);
    }

    @Test
    void reportsSystemInformation() throws Exception {
        assertThat(call(admin, "GET", "/system/status", null).body().path("leader").asBoolean()).isTrue();
        assertThat(call(admin, "GET", "/system/version", null).body().path("minecraftVersions").toString()).contains("1.21", "26.3");
        assertThat(call(admin, "GET", "/system/metrics", null).raw().body()).contains("# TYPE aether_players gauge", "aether_players 0.0");
        assertThat(call(admin, "GET", "/system/diagnostics", null).status()).isEqualTo(200);
        assertThat(call(admin, "GET", "/system/statistics", null).status()).isEqualTo(200);
        assertThat(call(admin, "GET", "/monitoring/metrics?range=6h", null).status()).isEqualTo(200);
        assertThat(call(admin, "GET", "/nothing/here", null).text("code")).isEqualTo("NOT_FOUND");
    }

    // ---- events --------------------------------------------------------------------------------------------------

    private static WebSocket connect(String token, BlockingQueue<JsonNode> received) {
        return HTTP.newWebSocketBuilder().header("Authorization", "Bearer " + token).buildAsync(URI.create(url.replace("http", "ws") + "/api/v1/ws"), new WebSocket.Listener() {
            private final StringBuilder text = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
                text.append(data);
                if (last) {
                    received.add(Json.mapper().readTree(text.toString()));
                    text.setLength(0);
                }
                socket.request(1);
                return null;
            }
        }).join();
    }

    @Test
    void streamsPermittedEvents() throws Exception {
        var all = new LinkedBlockingQueue<JsonNode>();
        var limited = new LinkedBlockingQueue<JsonNode>();
        var first = connect(admin, all);
        var second = connect(token("players.read"), limited);
        for (var socket : List.of(first, second)) {
            socket.sendText("{\"type\":\"subscribe\",\"events\":[\"*\"]}", true).join();
        }
        assertThat(all.poll(5, TimeUnit.SECONDS).path("type").asString()).isEqualTo("subscribed");
        assertThat(limited.poll(5, TimeUnit.SECONDS).path("type").asString()).isEqualTo("subscribed");
        call(admin, "POST", "/groups", GROUP.formatted("Events"));
        var event = all.poll(5, TimeUnit.SECONDS);
        while (event != null && !event.path("type").asString().equals("CloudConfigurationChanged")) {
            event = all.poll(5, TimeUnit.SECONDS);
        }
        assertThat(event).isNotNull();
        second.sendText("{\"type\":\"console\",\"instance\":\"x\"}", true).join();
        var next = limited.poll(5, TimeUnit.SECONDS);
        assertThat(next.path("code").asString()).as("the group event was not delivered before this").isEqualTo("FORBIDDEN");
        first.abort();
        second.abort();
        assertThat(HTTP.newWebSocketBuilder().buildAsync(URI.create(url.replace("http", "ws") + "/api/v1/ws"), new WebSocket.Listener() { }))
            .failsWithin(5, TimeUnit.SECONDS);
    }

    // ---- modules and dashboard -----------------------------------------------------------------------------------

    @Test
    void runsModules() throws Exception {
        assertThat(call(admin, "GET", "/modules", null).raw().body()).contains("\"id\":\"hello\"");
        assertThat(call(admin, "GET", "/modules/hello/api/greeting/Bo", null).status()).isEqualTo(409);
        assertThat(call(admin, "PUT", "/modules/hello/config", "{\"word\":\"Hi\",\"password\":\"s3cret\"}").raw().body()).contains("********").doesNotContain("s3cret");
        assertThat(call(admin, "POST", "/modules/hello/enable", null).text("state")).isEqualTo("ENABLED");
        assertThat(call(admin, "PUT", "/modules/hello/config", "{\"word\":\"Hey\",\"password\":\"********\"}").status()).isEqualTo(200);
        assertThat(call(admin, "GET", "/modules/hello/api/greeting/Bo?mark=!", null).text("text")).isEqualTo("Hey Bo! s3cret admin");
        assertThat(call(admin, "GET", "/permissions", null).raw().body()).contains("modules.hello.read");
        assertThat(call(token("groups.read"), "GET", "/modules/hello/api/greeting/Bo", null).status()).isEqualTo(403);
        assertThat(call(admin, "POST", "/modules/hello/api/note", "{\"a\":1}").status()).isEqualTo(204);
        assertThat(call(admin, "GET", "/modules/hello/api/note", null).body().path("a").asInt()).isEqualTo(1);
        var lobby = call(admin, "POST", "/modules/hello/api/lobbies/FromModule", "{}");
        assertThat(lobby.status()).as(lobby.raw().body()).isEqualTo(200);
        assertThat(call(admin, "GET", "/groups/FromModule", null).body().path("priority").asInt()).isEqualTo(3);
        assertThat(db.database().jdbc().sql("SELECT config::text FROM modules").query(String.class).single()).doesNotContain("s3cret");
        assertThat(call(admin, "POST", "/modules/hello/disable", null).text("state")).isEqualTo("INSTALLED");
    }

    @Test
    void servesTheDashboardWithAStrictPolicy() throws Exception {
        var page = send(HttpRequest.newBuilder(URI.create(url + "/")));
        assertThat(page.raw().headers().firstValue("Content-Security-Policy").orElseThrow())
            .contains("script-src 'self' 'sha256-").doesNotContain("script-src 'self' 'unsafe-inline'");
        assertThat(send(HttpRequest.newBuilder(URI.create(url + "/servers"))).raw().headers().firstValue("Location")).contains("/servers/");
        assertThat(send(HttpRequest.newBuilder(URI.create(url + "/servers/"))).raw().body()).isEqualTo("servers");
        for (var path : List.of("/../secret.txt", "/%2e%2e/secret.txt", "/..%2fsecret.txt", "/servers/..%5c..%5csecret.txt")) {
            var answer = send(HttpRequest.newBuilder(URI.create(url + path)));
            assertThat(answer.status()).as(path).isIn(400, 404);
            assertThat(answer.raw().body()).doesNotContain("secret");
        }
    }
}
