package cloud.aether.bridge.api;

/**
 * A message from a plugin on another server or proxy.
 *
 * @param sourceId id of the sender's server; verified by the node, so it cannot be forged by a plugin
 */
public record CloudMessage(String channel, String sourceId, String payload) {
}
