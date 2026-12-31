package cloud.aether.node.agent;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.protocol.Connection;
import cloud.aether.protocol.Dispatcher;
import cloud.aether.protocol.message.Handshake;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/** Opens connections to controllers. The controller's public key is pinned, so neither host names nor CAs matter. */
final class ControllerConnector {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    record Opened(Connection connection, Handshake.Hello hello) {
    }

    private ControllerConnector() {
    }

    static Opened open(String address, String fingerprint, Connection.Options options, Dispatcher<Connection> dispatcher) throws IOException {
        int colon = address.lastIndexOf(':');
        var socket = (SSLSocket) context(fingerprint).getSocketFactory().createSocket();
        try {
            socket.connect(new InetSocketAddress(address.substring(0, colon), Integer.parseInt(address.substring(colon + 1))), (int) TIMEOUT.toMillis());
            socket.setSoTimeout((int) TIMEOUT.toMillis());
            socket.startHandshake();
            var hello = new CompletableFuture<Handshake.Hello>();
            dispatcher.onEvent(Handshake.Hello.class, (c, m) -> hello.complete(m));
            var connection = new Connection(socket, options);
            connection.onClose(reason -> hello.completeExceptionally(new IOException(reason)));
            // The controller is authenticated by its key already.
            connection.markAuthenticated();
            connection.start(connection, dispatcher);
            try {
                return new Opened(connection, hello.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                connection.close();
                throw new IOException("The controller at " + address + " did not greet: " + AetherException.describe(e));
            } catch (InterruptedException e) {
                connection.close();
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    /** Redeems an enrollment token and returns the new identity. */
    static NodeIdentity enroll(String address, String token) throws IOException, GeneralSecurityException {
        var parts = token.strip().split("\\.");
        if (parts.length != 3 || !parts[0].equals("aether-enroll") || !parts[1].matches("[0-9a-f]{64}")) {
            throw AetherException.invalid("This is not an enrollment token");
        }
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var opened = open(address, parts[1], Connection.Options.DEFAULT, new Dispatcher<>());
        try (var connection = opened.connection()) {
            var enrolled = connection.request(new Handshake.Enroll(token.strip(), Base64.getEncoder().encodeToString(keys.getPublic().getEncoded())),
                Handshake.Enrolled.class).join();
            return NodeIdentity.create(enrolled.nodeId(), enrolled.rootId(), enrolled.name(), keys, parts[1], address);
        }
    }

    private static SSLContext context(String fingerprint) {
        try {
            var context = SSLContext.getInstance("TLSv1.3");
            context.init(null, new TrustManager[] {new PinnedKey(fingerprint)}, null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new AetherException(ErrorCode.INTERNAL, "TLS is not available", e);
        }
    }

    /** Trusts exactly one public key. TLS itself proves that the peer holds the private one. */
    private static final class PinnedKey extends X509ExtendedTrustManager {
        private final String fingerprint;

        private PinnedKey(String fingerprint) {
            this.fingerprint = fingerprint;
        }

        private void check(X509Certificate[] chain) throws CertificateException {
            var actual = Hashing.sha256Hex(chain[0].getPublicKey().getEncoded());
            if (!Hashing.constantTimeEquals(actual, fingerprint)) {
                throw new CertificateException("The controller's key " + actual + " does not match the pinned fingerprint " + fingerprint
                    + "; if the controller was reinstalled, enroll this node again");
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, java.net.Socket socket) throws CertificateException {
            check(chain);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine engine) throws CertificateException {
            check(chain);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            check(chain);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, java.net.Socket socket) throws CertificateException {
            throw new CertificateException("not a server");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, javax.net.ssl.SSLEngine engine) throws CertificateException {
            throw new CertificateException("not a server");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("not a server");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
