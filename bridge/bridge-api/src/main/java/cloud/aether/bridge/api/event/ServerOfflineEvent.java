package cloud.aether.bridge.api.event;

import cloud.aether.bridge.api.CloudServer;

/**
 * A server is stopping, crashed, or its root is gone.
 *
 * @param server last known state
 */
public record ServerOfflineEvent(CloudServer server) implements AetherEvent {
}
