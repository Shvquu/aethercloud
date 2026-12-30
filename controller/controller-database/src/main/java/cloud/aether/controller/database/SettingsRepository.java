package cloud.aether.controller.database;

import java.util.Optional;

/** Key-value settings. Encryption happens in the caller, which knows the master key. */
public final class SettingsRepository {
    public record Setting(String value, boolean encrypted) {
    }

    private final Database db;

    public SettingsRepository(Database db) {
        this.db = db;
    }

    public Optional<Setting> find(String key) {
        return db.jdbc().sql("SELECT value, encrypted FROM settings WHERE key = :key").param("key", key)
            .query((row, i) -> new Setting(row.getString("value"), row.getBoolean("encrypted"))).optional();
    }

    public void save(String key, Setting setting) {
        db.jdbc().sql("""
            INSERT INTO settings (key, value, encrypted, updated_at) VALUES (:key, :value, :encrypted, now())
            ON CONFLICT (key) DO UPDATE SET value = excluded.value, encrypted = excluded.encrypted, updated_at = now()""")
            .param("key", key).param("value", setting.value()).param("encrypted", setting.encrypted()).update();
    }

    /** Stores the value unless one exists, and returns the one that is in effect. */
    public Setting saveIfAbsent(String key, Setting setting) {
        db.jdbc().sql("INSERT INTO settings (key, value, encrypted, updated_at) VALUES (:key, :value, :encrypted, now()) ON CONFLICT DO NOTHING")
            .param("key", key).param("value", setting.value()).param("encrypted", setting.encrypted()).update();
        return find(key).orElseThrow();
    }
}
