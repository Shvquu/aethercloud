package cloud.aether.bridge.api.event;

import java.util.Map;

/** Metadata or maintenance of this server changed. */
public record MetadataChangedEvent(boolean maintenance, Map<String, String> metadata) implements AetherEvent {
}
