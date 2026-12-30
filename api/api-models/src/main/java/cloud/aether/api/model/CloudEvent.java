package cloud.aether.api.model;

import tools.jackson.databind.JsonNode;

import java.time.Instant;

/**
 * An infrastructure event as delivered over the WebSocket API.
 *
 * @param type       event name such as {@code ServerStarted}
 * @param permission permission a subscriber needs to receive it
 */
public record CloudEvent(String id, String type, Instant at, String permission, JsonNode data) {
}
