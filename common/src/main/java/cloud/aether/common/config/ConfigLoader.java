package cloud.aether.common.config;

import cloud.aether.common.util.Json;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads a YAML file into a record. Sources, later ones win:
 * <ol>
 *   <li>defaults in the record's compact constructor</li>
 *   <li>the YAML file, whose values may use {@code ${env:NAME}}, {@code ${env:NAME:default}} and {@code ${file:/path}}</li>
 *   <li>environment variables: {@code PREFIX_DATABASE__POOL_SIZE} sets {@code database.pool-size}</li>
 * </ol>
 * Keys are kebab-case. Unknown keys are errors, so typos do not go unnoticed.
 */
public final class ConfigLoader {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(env|file):([^}:]+)(?::([^}]*))?}");
    private static final YAMLMapper YAML = YAMLMapper.builder()
        .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.KEBAB_CASE)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .enable(tools.jackson.databind.MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
        .build();

    private final String envPrefix;
    private final Map<String, String> env;

    public ConfigLoader(String envPrefix, Map<String, String> env) {
        this.envPrefix = envPrefix + "_";
        this.env = env;
    }

    /** Loads {@code file}; a missing file is treated as empty so that containers can be configured by environment alone. */
    public <T> T load(Path file, Class<T> type) {
        try {
            var text = Files.exists(file) ? Files.readString(file) : "";
            return parse(text, type, file.toString());
        } catch (IOException e) {
            throw new ConfigException("Cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    public <T> T parse(String yaml, Class<T> type, String source) {
        try {
            var parsed = yaml.isBlank() ? null : YAML.readTree(yaml);
            var root = parsed instanceof ObjectNode object ? object : YAML.createObjectNode();
            interpolate(root);
            applyEnvironment(root);
            T config = YAML.treeToValue(root, type);
            if (config instanceof Validatable validatable) {
                var problems = new ArrayList<String>();
                validatable.validate(problems::add);
                if (!problems.isEmpty()) {
                    throw new ConfigException("Invalid configuration in " + source + ":\n  - " + String.join("\n  - ", problems));
                }
            }
            return config;
        } catch (JacksonException e) {
            throw new ConfigException("Invalid configuration in " + source + ": " + e.getOriginalMessage(), e);
        }
    }

    /** Parses YAML into plain JSON, for user-supplied documents such as group definitions. */
    public static JsonNode yamlToJson(String yaml) {
        return Json.mapper().readTree(YAML.readTree(yaml).toString());
    }

    public static String jsonToYaml(JsonNode node) {
        return YAML.writeValueAsString(node);
    }

    private void interpolate(ObjectNode node) {
        for (var entry : new ArrayList<>(node.properties())) {
            var value = entry.getValue();
            if (value instanceof ObjectNode child) {
                interpolate(child);
            } else if (value.isString() && value.stringValue().contains("${")) {
                node.set(entry.getKey(), StringNode.valueOf(resolve(value.stringValue())));
            }
        }
    }

    private String resolve(String text) {
        return PLACEHOLDER.matcher(text).replaceAll(match -> {
            var fallback = match.group(3);
            String value;
            if (match.group(1).equals("env")) {
                value = env.getOrDefault(match.group(2), fallback);
            } else {
                try {
                    value = Files.readString(Path.of(match.group(2))).strip();
                } catch (IOException e) {
                    value = fallback;
                }
            }
            if (value == null) {
                throw new ConfigException("Cannot resolve " + match.group());
            }
            return Matcher.quoteReplacement(value);
        });
    }

    private void applyEnvironment(ObjectNode root) {
        env.forEach((name, value) -> {
            if (!name.startsWith(envPrefix)) {
                return;
            }
            var path = name.substring(envPrefix.length()).toLowerCase(Locale.ROOT).split("__");
            var target = root;
            for (int i = 0; i < path.length - 1; i++) {
                var key = path[i].replace('_', '-');
                target = target.get(key) instanceof ObjectNode existing ? existing : target.putObject(key);
            }
            var key = path[path.length - 1].replace('_', '-');
            // YAML typing keeps numbers, booleans and [lists] usable from the environment.
            var trimmed = value.strip();
            target.set(key, trimmed.startsWith("[") ? YAML.readTree(trimmed) : StringNode.valueOf(value));
        });
    }
}
