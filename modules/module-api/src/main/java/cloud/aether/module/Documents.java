package cloud.aether.module;

import tools.jackson.databind.JsonNode;

import java.util.Map;

/** A named collection of JSON documents in the controller's database. */
public interface Documents {
    /** All documents, ordered by key. */
    Map<String, JsonNode> all();

    void save(String key, Object value);

    boolean delete(String key);

    /** Keeps the newest {@code count} documents, for logs. */
    void trim(int count);
}
