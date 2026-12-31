package cloud.aether.sdk;

import cloud.aether.api.model.PlayerMessage;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class TransportTest {
    private final List<HttpServer> servers = new ArrayList<>();
    private final List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());

    private String controller(int status, String body) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(server.getAddress().getPort() + " " + exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                + exchange.getRequestHeaders().getFirst("Authorization") + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        servers.add(server);
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static String nobody() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }
    }

    @AfterEach
    void stop() {
        servers.forEach(s -> s.stop(0));
    }

    private static AetherApiException failure(CompletableFuture<?> call) {
        var error = catchThrowable(call::join);
        assertThat(error).isInstanceOf(CompletionException.class).hasCauseInstanceOf(AetherApiException.class);
        return (AetherApiException) error.getCause();
    }

    @Test
    void findsTheLeadingControllerForReadsAndChanges() throws Exception {
        var standby = controller(503, "{\"code\":\"NOT_LEADER\",\"message\":\"standby\"}");
        var leader = controller(200, "[]");
        try (var client = AetherClient.builder().url(nobody()).url(standby).url(leader).token("t0k").build()) {
            assertThat(client.servers().create(new cloud.aether.api.model.CreateInstanceRequest("Lobby", null, 2, true)).join()).isEmpty();
            assertThat(requests).hasSize(2).allMatch(r -> r.contains("POST /api/v1/servers Bearer t0k {\"group\":\"Lobby\",\"count\":2,\"start\":true}"));
            client.roots().list().join();
            assertThat(requests).as("later calls go straight to the leader").hasSize(3).last().asString().startsWith(leader.substring(leader.lastIndexOf(':') + 1));
        }
    }

    @Test
    void reportsErrorsWithTheirCode() throws Exception {
        try (var client = AetherClient.builder().url(controller(404, "{\"code\":\"NOT_FOUND\",\"message\":\"Server 'a/b' does not exist\",\"requestId\":\"req1\"}")).build()) {
            var error = failure(client.servers().get("a/b"));
            assertThat(error.status()).isEqualTo(404);
            assertThat(error.code()).isEqualTo("NOT_FOUND");
            assertThat(error.requestId()).isEqualTo("req1");
            assertThat(requests.getFirst()).contains("/api/v1/servers/a%2Fb");
        }
        try (var client = AetherClient.builder().url(controller(502, "<html>")).build()) {
            assertThat(failure(client.servers().list()).code()).isEqualTo("HTTP_502");
        }
        try (var client = AetherClient.builder().url(controller(200, "<html>")).build()) {
            assertThat(failure(client.servers().list()).code()).isEqualTo("INVALID_RESPONSE");
        }
        try (var client = AetherClient.builder().url(nobody()).timeout(Duration.ofSeconds(2)).build()) {
            assertThat(failure(client.servers().list()).code()).isEqualTo("UNREACHABLE");
        }
    }

    @Test
    void readsAnswersOfNewerControllers() throws Exception {
        try (var client = AetherClient.builder().url(controller(200, "[{\"name\":\"A\",\"state\":\"HIBERNATING\",\"novelty\":1}]")).build()) {
            var server = client.servers().list().join().getFirst();
            assertThat(server.name()).isEqualTo("A");
            assertThat(server.state()).isNull();
        }
    }

    @Test
    void editsOnlyWhatChanges() throws Exception {
        try (var client = AetherClient.builder().url(controller(200, "{\"name\":\"Lobby\",\"minecraftVersion\":\"26.3\",\"variables\":{\"a\":\"1\"}}")).build()) {
            client.groups().edit("lobby", group -> group.instances(2, 5).variable("a", null).variable("b", "2")).join();
            assertThat(requests.getLast()).contains("PATCH /api/v1/groups/Lobby").endsWith("{\"minServers\":2,\"maxServers\":5,\"variables\":{\"a\":null,\"b\":\"2\"}}");
        }
        try (var client = AetherClient.builder().url(controller(200, "{\"players\":3}")).build()) {
            assertThat(client.players().broadcastToGroup("Lobby", PlayerMessage.chat("Hello")).join()).isEqualTo(3);
            assertThat(requests.getLast()).contains("POST /api/v1/players/broadcast").contains("\"chat\":\"Hello\"").endsWith("\"group\":\"Lobby\"}");
        }
    }

    @Test
    void sendsFiles(@TempDir Path directory) throws Exception {
        var file = Files.writeString(directory.resolve("t.zip"), "zip content");
        try (var client = AetherClient.builder().url(controller(201, "{\"name\":\"base\"}")).build()) {
            assertThat(client.templates().upload("base", file, "first & best").join().name()).isEqualTo("base");
            assertThat(requests.getFirst()).contains("versions?note=first+%26+best").endsWith("zip content");
        }
        try (var client = AetherClient.builder().url(controller(200, "archive")).build()) {
            assertThat(client.templates().download("base", 1, directory.resolve("out.zip")).join()).hasContent("archive");
        }
    }

    @Test
    void rejectsUnusableAddresses() {
        assertThatThrownBy(() -> AetherClient.builder().url("ftp://x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AetherClient.builder().build()).isInstanceOf(IllegalArgumentException.class);
    }
}
