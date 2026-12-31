package cloud.aether.bridge.api.event;

import cloud.aether.bridge.api.CloudServer;

/** A server started and accepts players. */
public record ServerOnlineEvent(CloudServer server) implements AetherEvent {
}
