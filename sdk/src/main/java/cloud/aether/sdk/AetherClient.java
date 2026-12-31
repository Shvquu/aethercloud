package cloud.aether.sdk;

import cloud.aether.api.model.InstanceKind;
import tools.jackson.databind.JsonNode;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Asynchronous client for an AETHER controller.
 *
 * <pre>{@code
 * try (var aether = AetherClient.builder().url("https://cloud.example.net").token(System.getenv("AETHER_TOKEN")).build()) {
 *     aether.servers().list().thenAccept(servers -> servers.forEach(s -> System.out.println(s.name() + " " + s.state()))).join();
 * }
 * }</pre>
 *
 * Every call returns a future that fails with {@link AetherApiException}. The client is thread-safe.
 */
public final class AetherClient implements AutoCloseable {
    private final HttpClient http;
    private final Transport transport;
    private final Events events;

    private AetherClient(HttpClient http, Transport transport) {
        this.http = http;
        this.transport = transport;
        this.events = new Events(transport);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final List<URI> urls = new ArrayList<>();
        private String token;
        private Duration timeout = Duration.ofSeconds(30);
        private String userAgent = "aether-sdk/" + cloud.aether.common.AetherVersion.current();
        private SSLContext tls;

        private Builder() {
        }

        /** Address of a controller. Add each controller of a cluster; the client finds the leading one. */
        public Builder url(String url) {
            var uri = URI.create(url.endsWith("/") ? url.substring(0, url.length() - 1) : url);
            if (uri.getHost() == null || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) {
                throw new IllegalArgumentException("The controller URL must start with https:// or http://");
            }
            urls.add(uri);
            return this;
        }

        /** An API token, or the token of a session from {@link Accounts#login}. */
        public Builder token(String value) {
            token = value;
            return this;
        }

        /** Limit for one request, 30 seconds by default. Uploads and downloads have their own. */
        public Builder timeout(Duration value) {
            timeout = value;
            return this;
        }

        public Builder userAgent(String value) {
            userAgent = value;
            return this;
        }

        public Builder sslContext(SSLContext value) {
            tls = value;
            return this;
        }

        /** Trusts the certificates in a PEM file in place of the public authorities, for controllers with a private certificate. */
        public Builder trustCertificates(Path pem) throws IOException {
            try (var in = Files.newInputStream(pem)) {
                var store = KeyStore.getInstance(KeyStore.getDefaultType());
                store.load(null, null);
                int index = 0;
                for (var certificate : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                    store.setCertificateEntry("trusted-" + index++, certificate);
                }
                var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                trust.init(store);
                tls = SSLContext.getInstance("TLS");
                tls.init(null, trust.getTrustManagers(), null);
                return this;
            } catch (GeneralSecurityException e) {
                throw new IOException(pem + " does not contain usable certificates", e);
            }
        }

        public AetherClient build() {
            if (urls.isEmpty()) {
                throw new IllegalArgumentException("At least one controller URL is required");
            }
            // Redirects are not followed, so the token never travels to another host.
            var http = HttpClient.newBuilder().connectTimeout(timeout.compareTo(Duration.ofSeconds(10)) < 0 ? timeout : Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER);
            if (tls != null) {
                http.sslContext(tls);
            }
            var client = http.build();
            return new AetherClient(client, new Transport(client, List.copyOf(urls), token, timeout, userAgent));
        }
    }

    public Instances servers() {
        return new Instances(transport, "/servers", InstanceKind.SERVER);
    }

    public Instances proxies() {
        return new Instances(transport, "/proxies", InstanceKind.PROXY);
    }

    public Groups groups() {
        return new Groups(transport, "/groups");
    }

    public Groups proxyGroups() {
        return new Groups(transport, "/proxy-groups");
    }

    public Roots roots() {
        return new Roots(transport);
    }

    public Nodes nodes() {
        return new Nodes(transport);
    }

    public Templates templates() {
        return new Templates(transport);
    }

    public Players players() {
        return new Players(transport);
    }

    public Backups backups() {
        return new Backups(transport);
    }

    public Monitoring monitoring() {
        return new Monitoring(transport);
    }

    public Cluster system() {
        return new Cluster(transport);
    }

    /** Sign-in, users, roles, API tokens and the audit log. */
    public Accounts accounts() {
        return new Accounts(transport);
    }

    public Modules modules() {
        return new Modules(transport);
    }

    /** Live events. The first subscription opens the connection. */
    public Events events() {
        return events;
    }

    /** Calls an endpoint this version of the client has no method for; {@code path} is relative to {@code /api/v1}. */
    public CompletableFuture<JsonNode> request(String method, String path, Object body) {
        return transport.call(method, path, body, Transport.type(JsonNode.class));
    }

    /** Uses another token from now on, for example after signing in. */
    public void token(String token) {
        transport.token(token);
    }

    @Override
    public void close() {
        events.close();
        http.shutdownNow();
    }
}
