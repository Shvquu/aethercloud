package cloud.aether.bridge.api.event;

/** The connection to the node agent was established or lost. It is restored automatically. */
public record ConnectionChangedEvent(boolean connected) implements AetherEvent {
}
