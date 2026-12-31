package cloud.aether.bridge.api;

import java.util.function.Consumer;

/** Connection to the cloud. */
public interface CloudManager {
    /** Whether the node agent is reachable. While it is not, information about other servers may be outdated. */
    boolean isConnected();

    /** Version of AETHER-Bridge. */
    String getVersion();

    /**
     * Sends a message to plugins on other servers and proxies. Messages are for notifications: they are not stored, and
     * servers that are offline or not connected at the moment do not get them.
     *
     * @param channel name that sender and receiver agree on, for example {@code myplugin:party}
     * @param payload up to 60,000 characters of text, for example JSON
     * @return false when it could not be sent because the node agent is not reachable
     */
    boolean publish(String channel, MessageTarget target, String payload);

    /** Receives messages of a channel, in order and never on the main thread. */
    Subscription receive(String channel, Consumer<CloudMessage> handler);
}
