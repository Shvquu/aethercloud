package cloud.aether.controller.api;

import cloud.aether.common.util.Json;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.cert.X509Certificate;
import java.time.Duration;

/** Asks the controller on this machine for its state, for installers and container health checks. */
final class HealthCheck {
    private HealthCheck() {
    }

    /** Returns 0 if the controller answers and reaches its database. A standby controller is healthy too. */
    static int run(ControllerConfig.Http http) {
        var host = switch (http.bind()) {
            case "0.0.0.0" -> "127.0.0.1";
            case "::" -> "[::1]";
            default -> http.bind().contains(":") ? "[" + http.bind() + "]" : http.bind();
        };
        try {
            var tls = SSLContext.getInstance("TLS");
            tls.init(null, new TrustManager[] {new AnyCertificate()}, null);
            try (var client = HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(5)).build()) {
                var uri = URI.create((http.tls() ? "https://" : "http://") + host + ":" + http.port() + "/api/v1/system/health");
                var response = client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
                var health = Json.mapper().readTree(response.body());
                var status = health.path("status").asString("");
                System.out.println(status + (health.path("leader").asBoolean(false) ? ", leading" : ", standby"));
                return status.equals("UP") ? 0 : 1;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 1;
        } catch (Exception e) {
            System.err.println("The controller does not answer: " + e);
            return 1;
        }
    }

    /** The certificate names the public host, but this asks the process on the same machine and sends nothing worth protecting. */
    private static final class AnyCertificate extends X509ExtendedTrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
