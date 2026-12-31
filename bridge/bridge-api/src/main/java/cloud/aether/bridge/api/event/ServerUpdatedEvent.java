package cloud.aether.bridge.api.event;

import cloud.aether.bridge.api.CloudServer;

/** Players, load or maintenance of a server changed. */
public record ServerUpdatedEvent(CloudServer previous, CloudServer server) implements AetherEvent {
}
