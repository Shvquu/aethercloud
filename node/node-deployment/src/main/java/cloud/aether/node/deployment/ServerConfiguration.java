package cloud.aether.node.deployment;

import cloud.aether.common.config.ConfigLoader;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.SafePaths;
import cloud.aether.protocol.message.NodeMessages.StartInstance;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.electronwill.nightconfig.toml.TomlWriter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Sets the options an instance needs to be part of the network. Everything else in the files comes from the templates;
 * options that are missing get their defaults from the server software itself.
 */
final class ServerConfiguration {
    private ServerConfiguration() {
    }

    static void write(StartInstance start, Path directory) throws IOException {
        if (start.software() == SoftwareType.CUSTOM) {
            return;
        }
        if (start.software().isProxy()) {
            velocity(start, directory);
        } else {
            minecraft(start, directory);
        }
    }

    // ---- Paper and Purpur ----------------------------------------------------------------------------------------

    private static void minecraft(StartInstance start, Path directory) throws IOException {
        if (start.eulaAccepted()) {
            Files.writeString(directory.resolve("eula.txt"), "# Accepted by the operator in the AETHER system settings\neula=true\n");
        }
        var file = directory.resolve("server.properties");
        var properties = new Properties();
        if (Files.exists(file)) {
            try (var in = Files.newBufferedReader(file)) {
                properties.load(in);
            }
        }
        properties.putAll(start.properties());
        // A group can opt out of the proxies by asking for online mode itself.
        boolean standalone = "true".equalsIgnoreCase(start.properties().get("online-mode"));
        properties.setProperty("server-port", String.valueOf(start.port()));
        properties.setProperty("server-ip", start.bindAddress().equals("0.0.0.0") ? "" : start.bindAddress());
        properties.setProperty("online-mode", String.valueOf(standalone));
        properties.setProperty("max-players", start.properties().getOrDefault("max-players", String.valueOf(start.maxPlayers())));
        store(properties, file);
        var paper = SafePaths.resolve(directory, "config/paper-global.yml");
        var root = yaml(paper);
        var velocity = object(object(root, "proxies"), "velocity");
        velocity.put("enabled", !standalone);
        velocity.put("online-mode", true);
        velocity.put("secret", standalone ? "" : start.forwardingSecret());
        writeYaml(paper, root);
        restrict(paper);
        if (!standalone) {
            // All players arrive from the few addresses of the proxies.
            var bukkit = directory.resolve("bukkit.yml");
            var settings = yaml(bukkit);
            object(settings, "settings").put("connection-throttle", -1);
            writeYaml(bukkit, settings);
        }
    }

    private static void store(Properties properties, Path file) throws IOException {
        // Properties.store writes a changing date and an arbitrary order.
        var sorted = new TreeMap<String, String>();
        properties.forEach((k, v) -> sorted.put(k.toString(), v.toString()));
        try (var writer = new java.io.StringWriter()) {
            for (var entry : sorted.entrySet()) {
                var single = new Properties();
                single.setProperty(entry.getKey(), entry.getValue());
                var line = new java.io.StringWriter();
                single.store(line, null);
                line.toString().lines().filter(l -> !l.startsWith("#")).forEach(l -> writer.write(l + "\n"));
            }
            Files.writeString(file, writer.toString());
        }
    }

    private static ObjectNode yaml(Path file) throws IOException {
        var parsed = Files.exists(file) ? ConfigLoader.yamlToJson(Files.readString(file)) : null;
        return parsed instanceof ObjectNode object ? object : JsonNodeFactory.instance.objectNode();
    }

    private static ObjectNode object(ObjectNode parent, String name) {
        JsonNode child = parent.get(name);
        return child instanceof ObjectNode object ? object : parent.putObject(name);
    }

    private static void writeYaml(Path file, ObjectNode content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, ConfigLoader.jsonToYaml(content));
    }

    private static void restrict(Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
    }

    // ---- Velocity ------------------------------------------------------------------------------------------------

    private static void velocity(StartInstance start, Path directory) throws IOException {
        var file = directory.resolve("velocity.toml");
        var config = Files.exists(file) ? new TomlParser().parse(Files.readString(file)) : CommentedConfig.inMemory();
        if (!config.contains("config-version")) {
            config.set("config-version", "2.7");
        }
        config.set("bind", start.bindAddress() + ":" + start.port());
        config.set("player-info-forwarding-mode", "modern");
        config.set("forwarding-secret-file", "forwarding.secret");
        start.properties().forEach((key, value) -> {
            if (!key.equals("bind") && !key.startsWith("player-info-forwarding") && !key.startsWith("forwarding-secret")) {
                config.set(key, typed(value));
            }
        });
        if (!config.contains("advanced.accepts-transfers")) {
            // A proxy that stops hands its players over to the others of its group.
            config.set("advanced.accepts-transfers", true);
        }
        if (!config.contains("show-max-players")) {
            config.set("show-max-players", start.maxPlayers());
        }
        if (!(config.get("servers") instanceof CommentedConfig)) {
            // Backends are registered at runtime. Without this table Velocity would invent example servers.
            var servers = config.createSubConfig();
            servers.set("try", new java.util.ArrayList<String>());
            config.set("servers", servers);
        }
        if (!(config.get("forced-hosts") instanceof CommentedConfig)) {
            config.set("forced-hosts", config.createSubConfig());
        }
        Files.writeString(file, new TomlWriter().writeToString(config), StandardCharsets.UTF_8);
        var secret = directory.resolve("forwarding.secret");
        Files.writeString(secret, start.forwardingSecret());
        restrict(secret);
    }

    private static Object typed(String value) {
        if (value.equals("true") || value.equals("false")) {
            return Boolean.valueOf(value);
        }
        return value.matches("-?\\d{1,9}") ? (Object) Integer.valueOf(value) : value;
    }
}
