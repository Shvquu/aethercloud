package cloud.aether.controller.database;

import cloud.aether.common.util.Json;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Activation, configuration and documents of extension modules. */
public final class ModuleRepository {
    public record ModuleRow(boolean enabled, JsonNode config) {
    }

    private final Database db;

    public ModuleRepository(Database db) {
        this.db = db;
    }

    public Optional<ModuleRow> find(String id) {
        return db.jdbc().sql("SELECT enabled, config FROM modules WHERE id = :id").param("id", id)
            .query((row, i) -> new ModuleRow(row.getBoolean("enabled"), Sql.read(row, "config", JsonNode.class))).optional();
    }

    public void save(String id, ModuleRow row) {
        db.jdbc().sql("""
            INSERT INTO modules (id, enabled, config) VALUES (:id, :enabled, :config)
            ON CONFLICT (id) DO UPDATE SET enabled = excluded.enabled, config = excluded.config""")
            .param("id", id).param("enabled", row.enabled()).param("config", Sql.json(row.config())).update();
    }

    public Map<String, JsonNode> documents(String module, String collection) {
        var result = new LinkedHashMap<String, JsonNode>();
        db.jdbc().sql("SELECT key, value FROM module_data WHERE module = :module AND collection = :collection ORDER BY key")
            .param("module", module).param("collection", collection)
            .query(row -> {
                result.put(row.getString("key"), Json.mapper().readTree(row.getString("value")));
            });
        return result;
    }

    public void saveDocument(String module, String collection, String key, JsonNode value) {
        db.jdbc().sql("""
            INSERT INTO module_data (module, collection, key, value, updated_at) VALUES (:module, :collection, :key, :value, now())
            ON CONFLICT (module, collection, key) DO UPDATE SET value = excluded.value, updated_at = now()""")
            .param("module", module).param("collection", collection).param("key", key).param("value", Sql.json(value)).update();
    }

    public boolean deleteDocument(String module, String collection, String key) {
        return db.jdbc().sql("DELETE FROM module_data WHERE module = :module AND collection = :collection AND key = :key")
            .param("module", module).param("collection", collection).param("key", key).update() > 0;
    }

    /** Keeps only the newest {@code keep} documents of a log-like collection. */
    public void trimDocuments(String module, String collection, int keep) {
        db.jdbc().sql("""
            DELETE FROM module_data WHERE module = :module AND collection = :collection AND key NOT IN (
                SELECT key FROM module_data WHERE module = :module AND collection = :collection ORDER BY updated_at DESC, key DESC LIMIT :keep)""")
            .param("module", module).param("collection", collection).param("keep", keep).update();
    }
}
