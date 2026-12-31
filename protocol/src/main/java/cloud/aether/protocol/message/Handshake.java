package cloud.aether.protocol.message;

import cloud.aether.api.model.HardwareInfo;
import cloud.aether.protocol.Messages;

import java.util.List;

/** Messages exchanged before a node is trusted. */
public final class Handshake {
    private Handshake() {
    }

    /**
     * First message on a connection, sent by the controller.
     *
     * @param nonce fresh random value the node signs
     * @param epoch leadership term; nodes refuse controllers with a lower epoch than they have seen
     */
    @Messages.Name("hello")
    public record Hello(String controllerId, long epoch, String nonce, int minProtocol, int maxProtocol, String version) {
    }

    /**
     * Redeems a one-time enrollment token and registers the node's public key.
     *
     * @param publicKey base64 X.509 encoding of an Ed25519 key
     */
    @Messages.Name("enroll")
    public record Enroll(String token, String publicKey) {
    }

    @Messages.Name("enrolled")
    public record Enrolled(String nodeId, String rootId, String name) {
    }

    /**
     * @param bootId    random per agent start; a new value resets event de-duplication
     * @param signature base64 signature over {@link cloud.aether.protocol.Protocol#authenticationPayload}
     */
    @Messages.Name("authenticate")
    public record Authenticate(String nodeId, String bootId, int minProtocol, int maxProtocol, String agentVersion, List<String> features,
                               String signature) {
    }

    @Messages.Name("authenticated")
    public record Authenticated(int protocol, String nodeName, String rootId, NodeSettings settings) {
    }

    /** Settings the controller distributes to a node. */
    @Messages.Name("node.settings")
    public record NodeSettings(int statsIntervalSeconds) {
    }

    /** Machine facts and every instance the node manages; sent after each (re)connect. */
    @Messages.Name("node.snapshot")
    public record NodeSnapshot(String hostname, HardwareInfo hardware, List<NodeMessages.InstanceReport> instances) {
    }

    /**
     * @param discard instances the controller does not know, for example because it was restored from a backup. They are stopped, and the
     *                files of persistent ones are set aside
     */
    @Messages.Name("node.snapshot.result")
    public record SnapshotResult(List<String> discard) {
    }
}
