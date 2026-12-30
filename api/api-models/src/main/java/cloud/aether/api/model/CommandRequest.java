package cloud.aether.api.model;

/** A line for the Minecraft or Velocity console. It is never passed to an operating system shell. */
public record CommandRequest(String command) {
}
