package cloud.aether.node.agent;

import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.protocol.Protocol;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.Optional;

/**
 * Who this node is and which controller it trusts. Created by enrollment and stored readable for the service user only.
 *
 * @param privateKey  base64 PKCS#8 encoding of the node's Ed25519 key; it never leaves the machine
 * @param fingerprint SHA-256 of the controller's TLS public key
 * @param controller  address used at enrollment
 */
record NodeIdentity(String nodeId, String rootId, String name, String privateKey, String fingerprint, String controller) {
    static Path file(NodeConfig config) {
        return config.data().resolve("identity.json");
    }

    static Optional<NodeIdentity> load(NodeConfig config) throws IOException {
        var file = file(config);
        return Files.exists(file) ? Optional.of(Json.read(Files.readString(file), NodeIdentity.class)) : Optional.empty();
    }

    static NodeIdentity create(String nodeId, String rootId, String name, KeyPair keys, String fingerprint, String controller) {
        return new NodeIdentity(nodeId, rootId, name, Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()), fingerprint, controller);
    }

    void save(NodeConfig config) throws IOException {
        Files.createDirectories(config.data());
        Files.deleteIfExists(file(config));
        SecretBox.writePrivate(file(config), Json.write(this));
    }

    String sign(String nonce, String bootId) throws GeneralSecurityException {
        PrivateKey key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKey)));
        var signature = Signature.getInstance("Ed25519");
        signature.initSign(key);
        signature.update(Protocol.authenticationPayload(nonce, nodeId, bootId, fingerprint));
        return Base64.getEncoder().encodeToString(signature.sign());
    }

    @Override
    public String toString() {
        return "NodeIdentity[" + name + "]";
    }
}
