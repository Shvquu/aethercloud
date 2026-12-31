package cloud.aether.common.config;

/** The configuration cannot be used; the message lists what the operator has to fix. */
public final class ConfigException extends RuntimeException {
    public ConfigException(String message, Throwable cause) {
        super(message, cause);
    }

    public ConfigException(String message) {
        super(message);
    }
}
