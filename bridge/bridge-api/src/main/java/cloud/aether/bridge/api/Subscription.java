package cloud.aether.bridge.api;

/** Ends when closed, and by itself when the plugin that made it is disabled. */
public interface Subscription extends AutoCloseable {
    @Override
    void close();
}
