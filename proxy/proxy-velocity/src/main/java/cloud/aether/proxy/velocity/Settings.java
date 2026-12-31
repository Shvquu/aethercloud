package cloud.aether.proxy.velocity;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/** The file {@code aether-proxy.properties} on top of the defaults in the jar. */
final class Settings {
    private static final String FILE = "aether-proxy.properties";

    private final Properties values;

    private Settings(Properties values) {
        this.values = values;
    }

    static Settings load(Path directory) throws IOException {
        var defaults = new Properties();
        try (var in = Settings.class.getResourceAsStream("/" + FILE)) {
            var bytes = in.readAllBytes();
            defaults.load(new java.io.StringReader(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
            var file = directory.resolve(FILE);
            if (!Files.exists(file)) {
                Files.createDirectories(directory);
                Files.write(file, bytes);
            }
            var values = new Properties(defaults);
            try (var reader = Files.newBufferedReader(file)) {
                values.load(reader);
            }
            return new Settings(values);
        }
    }

    List<String> hubCommands() {
        return Arrays.stream(values.getProperty("hub.commands").split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    boolean networkPlayersInPing() {
        return Boolean.parseBoolean(values.getProperty("ping.network-players").strip());
    }

    boolean has(String key) {
        return !values.getProperty(key).isBlank();
    }

    Component text(String key) {
        return text(key, "", Component.empty());
    }

    Component text(String key, String server) {
        return text(key, server, Component.empty());
    }

    Component text(String key, String server, Component reason) {
        return MiniMessage.miniMessage().deserialize(values.getProperty(key), Placeholder.unparsed("server", server), Placeholder.component("reason", reason));
    }
}
