package cloud.aether.bridge.api.event;

/**
 * AETHER is about to stop or restart this server. Players are warned and moved away first.
 *
 * @param reason what caused it, such as a scale-down or an update; may be empty
 */
public record ServerStoppingEvent(String reason) implements AetherEvent {
}
