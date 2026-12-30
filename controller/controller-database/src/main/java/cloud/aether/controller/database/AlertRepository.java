package cloud.aether.controller.database;

import cloud.aether.api.model.AlertView;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.Optional;

public final class AlertRepository {
    private static final RowMapper<AlertView> MAPPER = (row, i) -> new AlertView(row.getString("id"), row.getString("rule"),
        AlertView.Severity.valueOf(row.getString("severity")), row.getString("subject_type"), row.getString("subject_id"),
        row.getString("subject_name"), row.getString("message"), Sql.instant(row, "opened_at"), Sql.instant(row, "resolved_at"));

    private final Database db;

    public AlertRepository(Database db) {
        this.db = db;
    }

    /** Opens the alert unless the same rule is already open for the subject. */
    public boolean open(AlertView alert) {
        return db.jdbc().sql("""
            INSERT INTO alerts (id, rule, severity, subject_type, subject_id, subject_name, message, opened_at)
            VALUES (:id, :rule, :severity, :type, :subject, :name, :message, :at) ON CONFLICT DO NOTHING""")
            .param("id", alert.id()).param("rule", alert.rule()).param("severity", alert.severity().name()).param("type", alert.subjectType())
            .param("subject", alert.subjectId()).param("name", alert.subjectName()).param("message", alert.message())
            .param("at", Sql.time(alert.openedAt())).update() > 0;
    }

    public Optional<AlertView> resolve(String rule, String subjectId) {
        return db.jdbc().sql("UPDATE alerts SET resolved_at = now() WHERE rule = :rule AND subject_id = :subject AND resolved_at IS NULL RETURNING *")
            .param("rule", rule).param("subject", subjectId).query(MAPPER).optional();
    }

    public List<AlertView> findOpen() {
        return db.jdbc().sql("SELECT * FROM alerts WHERE resolved_at IS NULL ORDER BY opened_at DESC").query(MAPPER).list();
    }

    public List<AlertView> findRecent(int limit) {
        return db.jdbc().sql("SELECT * FROM alerts ORDER BY resolved_at IS NOT NULL, opened_at DESC LIMIT :limit").param("limit", limit)
            .query(MAPPER).list();
    }
}
