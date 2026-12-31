package cloud.aether.protocol;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;

/**
 * Version rules of the AETHER wire protocol.
 *
 * <p>Peers exchange the range they support and use the highest common version. Within a version only additive changes
 * are allowed: new optional fields and new message types. Receivers ignore unknown fields and unknown events and answer
 * unknown requests with {@code UNSUPPORTED}. Anything else needs a new version.
 */
public final class Protocol {
    public static final int MIN_VERSION = 1;
    public static final int MAX_VERSION = 1;

    /** Largest frame after authentication. */
    public static final int MAX_FRAME = 8 * 1024 * 1024;
    /** Largest frame accepted from a peer that has not authenticated yet. */
    public static final int MAX_FRAME_UNAUTHENTICATED = 64 * 1024;
    /** Bytes of template data per chunk, before base64. */
    public static final int CHUNK_SIZE = 512 * 1024;

    private Protocol() {
    }

    public static int negotiate(int peerMin, int peerMax) {
        int version = Math.min(MAX_VERSION, peerMax);
        if (version < MIN_VERSION || version < peerMin) {
            throw new AetherException(ErrorCode.UNSUPPORTED, "No common protocol version: this side speaks " + MIN_VERSION + "-" + MAX_VERSION
                + ", the peer " + peerMin + "-" + peerMax);
        }
        return version;
    }

    /** Text a node signs to prove its identity. Binding the TLS key prevents relaying the signature to another endpoint. */
    public static byte[] authenticationPayload(String nonce, String nodeId, String bootId, String controllerFingerprint) {
        return String.join("\n", "aether-node-auth-v1", nonce, nodeId, bootId, controllerFingerprint)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
