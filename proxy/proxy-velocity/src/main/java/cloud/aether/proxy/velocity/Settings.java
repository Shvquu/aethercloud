package cloud.aether.proxy.velocity;

import cloud.aether.api.model.ProxySpec;
import cloud.aether.protocol.message.Backends;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Settings of this proxy: the file {@code aether-proxy.properties} on top of the defaults in the jar, and what the controller has for the proxy
 * group, which comes first and can change at any time.
 */
final class Settings {
    private static final String FILE = "aether-proxy.properties";

    private static final String MESSAGE = "message.";

    private final Properties values;
    private final Logger log;
    /** Null until the controller has sent it, and for a group that it does not know. */
    private volatile Backends.ProxyGroup group;
    private final Set<String> unreadable = ConcurrentHashMap.newKeySet();

    private Settings(Properties values, Logger log) {
        this.values = values;
        this.log = log;
    }

    static Settings load(Path directory, Logger log) throws IOException {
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
            return new Settings(values, log);
        }
    }

    void apply(Backends.Snapshot network, String proxyGroup) {
        group = network.proxyGroups().stream().filter(g -> g.group().equals(proxyGroup)).findFirst().orElse(null);
    }

    /** What the group shows to players; empty texts where nothing is set. */
    ProxySpec look() {
        var current = group;
        return current == null ? ProxySpec.defaults() : current.settings();
    }

    /** Whether maintenance of the proxy group sends players away, not only keeps them out. */
    boolean mustLeaveProxy() {
        var current = group;
        return current != null && current.maintenance() && current.kickAtMaintenance();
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
        return render(template(key), Placeholder.unparsed("server", server), Placeholder.component("reason", reason));
    }

    /** The text for a message: of the proxy group, or else of the file. */
    String template(String key) {
        var current = group;
        var own = current == null || !key.startsWith(MESSAGE) ? null : current.messages().get(key.substring(MESSAGE.length()));
        return own == null ? values.getProperty(key) : own;
    }

    /** Never fails: a text that MiniMessage refuses is shown as it is. */
    Component render(String text, TagResolver... tags) {
        try {
            return MiniMessage.miniMessage().deserialize(text, tags);
        } catch (RuntimeException e) {
            if (unreadable.size() < 100 && unreadable.add(text)) {
                log.warn("This text is not valid MiniMessage and is shown as it is: {} ({})", text, e.getMessage());
            }
            return Component.text(text);
        }
    }
}
