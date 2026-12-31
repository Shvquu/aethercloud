package cloud.aether.common.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The JSON dialect of AETHER: unknown fields are ignored so older components accept newer peers. */
public final class Json {
    private static final JsonMapper MAPPER = configure(JsonMapper.builder()).build();

    private Json() {
    }

    public static JsonMapper mapper() {
        return MAPPER;
    }

    public static JsonMapper.Builder configure(JsonMapper.Builder builder) {
        return builder
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .changeDefaultPropertyInclusion(v -> v.withValueInclusion(JsonInclude.Include.NON_NULL));
    }

    public static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    public static <T> T read(String json, Class<T> type) {
        return MAPPER.readValue(json, type);
    }

    public static JsonNode tree(Object value) {
        return MAPPER.valueToTree(value);
    }

    /**
     * What has to change to turn {@code from} into {@code to}, as a JSON Merge Patch (RFC 7396): only fields that differ, with null for those
     * that are gone.
     */
    public static ObjectNode diff(Object from, Object to) {
        return difference(MAPPER.valueToTree(from), MAPPER.valueToTree(to));
    }

    private static ObjectNode difference(ObjectNode from, ObjectNode to) {
        var patch = MAPPER.createObjectNode();
        from.propertyNames().stream().filter(name -> !to.has(name)).forEach(patch::putNull);
        to.properties().forEach(field -> {
            var before = from.get(field.getKey());
            if (before instanceof ObjectNode a && field.getValue() instanceof ObjectNode b) {
                var inner = difference(a, b);
                if (!inner.isEmpty()) {
                    patch.set(field.getKey(), inner);
                }
            } else if (!field.getValue().equals(before)) {
                patch.set(field.getKey(), field.getValue());
            }
        });
        return patch;
    }

    /** Applies a JSON Merge Patch (RFC 7396) to a copy of {@code target}. */
    public static ObjectNode patch(ObjectNode target, ObjectNode patch) {
        var result = target.deepCopy();
        patch.properties().forEach(field -> {
            var value = field.getValue();
            if (value.isNull()) {
                result.remove(field.getKey());
            } else if (value instanceof ObjectNode inner) {
                result.set(field.getKey(), patch(result.get(field.getKey()) instanceof ObjectNode old ? old : MAPPER.createObjectNode(), inner));
            } else {
                result.set(field.getKey(), value);
            }
        });
        return result;
    }
}
