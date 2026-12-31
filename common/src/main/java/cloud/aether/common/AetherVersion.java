package cloud.aether.common;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Properties;

/** Build version of the running AETHER component. */
public final class AetherVersion {
    private static final String VERSION = load();

    private AetherVersion() {
    }

    public static String current() {
        return VERSION;
    }

    private static String load() {
        try (var in = AetherVersion.class.getResourceAsStream("/cloud/aether/version.properties")) {
            if (in == null) {
                return "unknown";
            }
            var properties = new Properties();
            properties.load(in);
            return properties.getProperty("version", "unknown");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
