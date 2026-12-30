package cloud.aether.controller.security;

import cloud.aether.common.crypto.Hashing;
import cloud.aether.protocol.Protocol;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** Enrollment tokens and signature checks for node agents. */
public final class NodeCredentials {
    private static final String PREFIX = "aether-enroll";

    /**
     * @param token text handed to the operator, including the controller's TLS fingerprint
     * @param hash  digest to store
     */
    public record EnrollmentToken(String token, String hash) {
        @Override
        public String toString() {
            return "EnrollmentToken[]";
        }
    }

    private NodeCredentials() {
    }

    public static EnrollmentToken newEnrollmentToken(String tlsFingerprint) {
        var secret = Hashing.randomSecret(32);
        return new EnrollmentToken(PREFIX + "." + tlsFingerprint + "." + secret, Hashing.sha256Hex(secret));
    }

    /** Accepts Ed25519 keys only. */
    public static PublicKey parsePublicKey(String base64) throws GeneralSecurityException {
        try {
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new GeneralSecurityException("Malformed key", e);
        }
    }

    public static boolean verify(String publicKey, String nonce, String nodeId, String bootId, String tlsFingerprint, String signature) {
        try {
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(parsePublicKey(publicKey));
            verifier.update(Protocol.authenticationPayload(nonce, nodeId, bootId, tlsFingerprint));
            return verifier.verify(Base64.getDecoder().decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException | NullPointerException e) {
            return false;
        }
    }
}
