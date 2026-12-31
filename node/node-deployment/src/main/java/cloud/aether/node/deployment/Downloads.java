package cloud.aether.node.deployment;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;

/** HTTP downloads with checksums. A file appears at its destination only when it is complete and verified. */
public final class Downloads {
    private static final Logger LOG = LoggerFactory.getLogger(Downloads.class);
    private static final int ATTEMPTS = 3;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL)
        .proxy(java.net.ProxySelector.getDefault()).build();
    private final String userAgent;

    public Downloads(String userAgent) {
        this.userAgent = userAgent;
    }

    public JsonNode json(String url) {
        return attempt(url, () -> {
            var response = http.send(request(url, Duration.ofSeconds(30)), HttpResponse.BodyHandlers.ofString());
            check(url, response.statusCode());
            return Json.mapper().readTree(response.body());
        });
    }

    /**
     * @param algorithm digest algorithm of {@code checksum}, for example SHA-256
     */
    public void file(String url, Path target, String algorithm, String checksum) {
        attempt(url, () -> {
            Files.createDirectories(target.toAbsolutePath().getParent());
            var part = Files.createTempFile(target.toAbsolutePath().getParent(), target.getFileName().toString(), ".part");
            try {
                var response = http.send(request(url, Duration.ofMinutes(10)), HttpResponse.BodyHandlers.ofFile(part));
                check(url, response.statusCode());
                var actual = digest(part, algorithm);
                if (!actual.equalsIgnoreCase(checksum)) {
                    throw new IOException(algorithm + " mismatch: expected " + checksum + " but got " + actual);
                }
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(part);
            }
            LOG.info("Downloaded {}", target.getFileName());
            return null;
        });
    }

    private HttpRequest request(String url, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", userAgent).timeout(timeout).build();
    }

    private static void check(String url, int status) throws IOException {
        if (status == 404) {
            throw AetherException.notFound("Download", url);
        }
        if (status != 200) {
            throw new IOException("HTTP " + status);
        }
    }

    static String digest(Path file, String algorithm) throws IOException {
        try (var in = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance(algorithm);
            var buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private interface Action<T> {
        T run() throws IOException, InterruptedException;
    }

    private static <T> T attempt(String url, Action<T> action) {
        for (int attempt = 1; ; attempt++) {
            try {
                return action.run();
            } catch (IOException e) {
                if (attempt == ATTEMPTS) {
                    throw new AetherException(ErrorCode.UPSTREAM_FAILED, "Download from " + url + " failed: " + (e.getMessage() == null ? e.toString() : e.getMessage()), e);
                }
                pause(attempt);
            } catch (InterruptedException e) {
                throw interrupted();
            }
        }
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(attempt * 1000L);
        } catch (InterruptedException e) {
            throw interrupted();
        }
    }

    private static AetherException interrupted() {
        Thread.currentThread().interrupt();
        return AetherException.conflict("Interrupted");
    }
}
