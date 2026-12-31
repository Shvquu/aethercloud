package cloud.aether.controller.database;

import cloud.aether.api.model.AuditEntry;
import cloud.aether.api.model.Page;

import java.time.Duration;
import java.util.Map;

/** The append-only audit log. */
public final class AuditRepository {
    private final Database db;

    public AuditRepository(Database db) {
        this.db = db;
    }

    public void append(String actor, String actorType, String ip, String action, String target, boolean success, Map<String, ?> details) {
        db.jdbc().sql("""
            INSERT INTO audit_log (at, actor, actor_type, ip, action, target, success, details)
            VALUES (now(), :actor, :type, :ip, :action, :target, :success, :details)""")
            .param("actor", actor).param("type", actorType).param("ip", ip).param("action", action).param("target", Sql.truncate(target, 500))
            .param("success", success).param("details", Sql.json(details)).update();
    }

    public Page<AuditEntry> find(String actor, String action, Long before, int limit) {
        var entries = db.jdbc().sql("""
            SELECT * FROM audit_log
            WHERE (:actor::text IS NULL OR actor = :actor::text) AND (:action::text IS NULL OR position(lower(:action::text) IN lower(action)) > 0)
              AND (:before::bigint IS NULL OR id < :before::bigint)
            ORDER BY id DESC LIMIT :limit""").param("actor", actor).param("action", action).param("before", before).param("limit", limit)
            .query((row, i) -> new AuditEntry(row.getLong("id"), Sql.instant(row, "at"), row.getString("actor"), row.getString("actor_type"),
                row.getString("ip"), row.getString("action"), row.getString("target"), row.getBoolean("success"), Sql.objectMap(row, "details")))
            .list();
        return new Page<>(entries, entries.size() < limit ? null : Long.toString(entries.getLast().id()));
    }

    public void deleteOlderThan(Duration age) {
        db.jdbc().sql("DELETE FROM audit_log WHERE at < now() - make_interval(secs => :age)").param("age", age.toSeconds()).update();
    }
}
