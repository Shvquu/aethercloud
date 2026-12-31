package cloud.aether.controller.database;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.InstanceKind;
import org.springframework.jdbc.core.RowMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Optional;

/** What the controller knows about backups. The files lie on the nodes. */
public final class BackupRepository {
    private static final RowMapper<Backup> MAPPER = (row, i) -> new Backup(new BackupView(row.getString("id"),
        BackupView.State.valueOf(row.getString("state")), BackupView.Reason.valueOf(row.getString("reason")), row.getString("note"),
        row.getString("instance_id"), row.getString("instance_name"), InstanceKind.valueOf(row.getString("kind")), row.getString("group_name"),
        row.getString("version"), row.getString("root_id"), row.getString("root_name"), row.getLong("size_bytes"), row.getLong("data_bytes"),
        row.getInt("files"), Sql.strings(row, "warnings"), row.getString("error"), Sql.instant(row, "created_at"), Sql.instant(row, "finished_at"),
        row.getString("restoring_to"), Sql.instant(row, "restored_at")), Sql.instant(row, "changed_at"));

    private final Database db;

    public BackupRepository(Database db) {
        this.db = db;
    }

    /** Newest first. */
    public List<Backup> findAll() {
        return db.jdbc().sql("SELECT * FROM backups ORDER BY created_at DESC, id DESC").query(MAPPER).list();
    }

    /** Newest first. */
    public List<Backup> findByInstance(String instanceId) {
        return db.jdbc().sql("SELECT * FROM backups WHERE instance_id = :instance ORDER BY created_at DESC, id DESC").param("instance", instanceId)
            .query(MAPPER).list();
    }

    public Optional<Backup> find(String id) {
        return db.jdbc().sql("SELECT * FROM backups WHERE id = :id").param("id", id).query(MAPPER).optional();
    }

    /** Inserts or replaces the row. */
    public void save(Backup backup) {
        var view = backup.view();
        var params = new HashMap<String, Object>();
        params.put("id", view.id());
        params.put("state", view.state().name());
        params.put("reason", view.reason().name());
        params.put("note", view.note());
        params.put("instance", view.instanceId());
        params.put("name", view.instanceName());
        params.put("kind", view.kind().name());
        params.put("group", view.group());
        params.put("version", view.version());
        params.put("root", view.rootId());
        params.put("rootName", view.rootName());
        params.put("size", view.sizeBytes());
        params.put("data", view.dataBytes());
        params.put("files", view.files());
        params.put("warnings", Sql.json(view.warnings()));
        params.put("error", Sql.truncate(view.error(), 2000));
        params.put("created", Sql.time(view.createdAt()));
        params.put("finished", Sql.time(view.finishedAt()));
        params.put("restoringTo", view.restoringTo());
        params.put("restored", Sql.time(view.restoredAt()));
        params.put("changed", Sql.time(backup.changedAt()));
        db.jdbc().sql("""
            INSERT INTO backups (id, state, reason, note, instance_id, instance_name, kind, group_name, version, root_id, root_name, size_bytes, data_bytes,
                files, warnings, error, created_at, finished_at, restoring_to, restored_at, changed_at)
            VALUES (:id, :state, :reason, :note, :instance, :name, :kind, :group, :version, :root, :rootName, :size, :data, :files, :warnings, :error,
                :created, :finished, :restoringTo, :restored, :changed)
            ON CONFLICT (id) DO UPDATE SET state = excluded.state, root_id = excluded.root_id, root_name = excluded.root_name,
                size_bytes = excluded.size_bytes, data_bytes = excluded.data_bytes, files = excluded.files, warnings = excluded.warnings,
                error = excluded.error, finished_at = excluded.finished_at, restoring_to = excluded.restoring_to, restored_at = excluded.restored_at,
                changed_at = excluded.changed_at""").params(params).update();
    }

    public boolean delete(String id) {
        return db.jdbc().sql("DELETE FROM backups WHERE id = :id").param("id", id).update() > 0;
    }
}
