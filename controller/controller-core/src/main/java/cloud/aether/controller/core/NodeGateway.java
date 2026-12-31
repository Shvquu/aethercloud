package cloud.aether.controller.core;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/** Sends messages to connected node agents. Implemented by the network layer. */
public interface NodeGateway {
    boolean isConnected(String nodeId);

    /** Fails with NODE_UNAVAILABLE when the node is not connected. */
    <T> CompletableFuture<T> request(String nodeId, Object message, Class<T> responseType, Duration timeout);

    default <T> CompletableFuture<T> request(String nodeId, Object message, Class<T> responseType) {
        return request(nodeId, message, responseType, Duration.ofSeconds(15));
    }

    boolean send(String nodeId, Object message);

    /** Closes the node's connection, for example after its root was removed. */
    void disconnect(String nodeId, String reason);
}
