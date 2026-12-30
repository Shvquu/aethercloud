package cloud.aether.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

/**
 * One frame on the wire. Field names are short because they are sent with every message.
 *
 * @param kind  how the receiver treats the frame
 * @param id    correlation id; a response repeats the id of its request
 * @param type  message name, see {@link Messages}
 * @param seq   sequence number of a reliable event, acknowledged by the receiver
 * @param body  the message
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Envelope(Kind kind, String id, String type, Long seq, JsonNode body) {
    public enum Kind {
        /** Expects a RESPONSE or ERROR with the same id. */
        REQUEST,
        RESPONSE,
        ERROR,
        /** One-way message; acknowledged when it carries a sequence number. */
        EVENT,
        ACK,
        PING,
        PONG
    }
}
