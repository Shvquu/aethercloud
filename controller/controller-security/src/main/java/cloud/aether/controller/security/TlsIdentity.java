package cloud.aether.controller.security;

import cloud.aether.common.crypto.Hashing;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * The controller's TLS key and certificate for node connections. Nodes pin the SHA-256 fingerprint of the public key,
 * which they learn from their enrollment token, so no certificate authority is involved.
 */
public final class TlsIdentity {
    private static final Logger LOG = LoggerFactory.getLogger(TlsIdentity.class);
    private static final String ALIAS = "aether-controller";

    private final SSLContext context;
    private final String fingerprint;

    private TlsIdentity(SSLContext context, String fingerprint) {
        this.context = context;
        this.fingerprint = fingerprint;
    }

    /** Loads the key store, or creates one with a new self-signed certificate. The file permissions protect it. */
    public static TlsIdentity loadOrCreate(Path file, String password) {
        try {
            var secret = (password == null ? "aether" : password).toCharArray();
            var store = KeyStore.getInstance("PKCS12");
            if (Files.exists(file)) {
                try (var in = Files.newInputStream(file)) {
                    store.load(in, secret);
                }
            } else {
                store.load(null, null);
                create(store, secret);
                Files.createDirectories(file.toAbsolutePath().getParent());
                if (Files.getFileStore(file.toAbsolutePath().getParent()).supportsFileAttributeView("posix")) {
                    Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                }
                try (var out = Files.newOutputStream(file)) {
                    store.store(out, secret);
                }
                LOG.info("Created a new controller TLS identity in {}", file);
            }
            var alias = store.containsAlias(ALIAS) ? ALIAS : store.aliases().nextElement();
            var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, secret);
            var context = SSLContext.getInstance("TLSv1.3");
            context.init(keys.getKeyManagers(), null, null);
            return new TlsIdentity(context, fingerprint((X509Certificate) store.getCertificate(alias)));
        } catch (GeneralSecurityException | IOException | OperatorCreationException e) {
            throw new IllegalStateException("Cannot load the controller TLS identity from " + file, e);
        }
    }

    private static void create(KeyStore store, char[] secret) throws GeneralSecurityException, OperatorCreationException, IOException {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var pair = generator.generateKeyPair();
        var name = new X500Name("CN=AETHER Controller");
        var now = Instant.now();
        var certificate = new JcaX509CertificateConverter().getCertificate(new JcaX509v3CertificateBuilder(name,
            new BigInteger(120, new SecureRandom()), Date.from(now.minus(Duration.ofDays(1))), Date.from(now.plus(Duration.ofDays(3650))), name,
            pair.getPublic()).build(new JcaContentSignerBuilder("SHA256withECDSA").build(pair.getPrivate())));
        store.setKeyEntry(ALIAS, pair.getPrivate(), secret, new X509Certificate[] {certificate});
    }

    public static String fingerprint(X509Certificate certificate) {
        return Hashing.sha256Hex(certificate.getPublicKey().getEncoded());
    }

    public SSLContext context() {
        return context;
    }

    public String fingerprint() {
        return fingerprint;
    }
}
