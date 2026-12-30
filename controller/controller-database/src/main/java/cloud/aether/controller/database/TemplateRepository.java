package cloud.aether.controller.database;

import cloud.aether.api.model.TemplateView;
import cloud.aether.api.model.TemplateView.TemplateScope;
import cloud.aether.api.model.TemplateView.TemplateStorage;

import java.util.List;
import java.util.Optional;

/** Template metadata; archives live in the template storage. */
public final class TemplateRepository {
    private final Database db;

    public TemplateRepository(Database db) {
        this.db = db;
    }

    public List<TemplateView> findAll() {
        return query("ORDER BY name", null);
    }

    public Optional<TemplateView> find(String name) {
        return query("WHERE name = :name", name).stream().findFirst();
    }

    private List<TemplateView> query(String clause, String name) {
        return db.jdbc().sql("SELECT * FROM templates " + clause).params(name == null ? java.util.Map.of() : java.util.Map.of("name", name))
            .query((row, i) -> new TemplateView(row.getString("name"), TemplateScope.valueOf(row.getString("scope")), row.getString("parent"),
                TemplateStorage.valueOf(row.getString("storage")), row.getString("description"), Sql.integer(row, "active_version"),
                Sql.strings(row, "exclusions"), Sql.stringMap(row, "variables"), versions(row.getString("name")), Sql.instant(row, "created_at")))
            .list();
    }

    private List<TemplateView.Version> versions(String template) {
        return db.jdbc().sql("SELECT * FROM template_versions WHERE template = :template ORDER BY version DESC").param("template", template)
            .query((row, i) -> new TemplateView.Version(row.getInt("version"), row.getString("sha256"), row.getLong("size_bytes"),
                row.getInt("files"), row.getString("source"), row.getString("note"), row.getString("created_by"), Sql.instant(row, "created_at")))
            .list();
    }

    public void save(TemplateView template) {
        db.jdbc().sql("""
            INSERT INTO templates (name, scope, parent, storage, description, active_version, exclusions, variables, created_at)
            VALUES (:name, :scope, :parent, :storage, :description, :active, :exclusions, :variables, now())
            ON CONFLICT (name) DO UPDATE SET scope = excluded.scope, parent = excluded.parent, description = excluded.description,
                active_version = excluded.active_version, exclusions = excluded.exclusions, variables = excluded.variables""")
            .param("name", template.name()).param("scope", template.scope().name()).param("parent", template.parent())
            .param("storage", template.storage().name()).param("description", template.description()).param("active", template.activeVersion())
            .param("exclusions", Sql.json(template.exclusions())).param("variables", Sql.json(template.variables())).update();
    }

    /** Stores the next version and makes it active. */
    public void addVersion(String template, TemplateView.Version version) {
        db.inTransaction(() -> {
            db.jdbc().sql("""
                INSERT INTO template_versions (template, version, sha256, size_bytes, files, source, note, created_by, created_at)
                VALUES (:template, :version, :sha, :size, :files, :source, :note, :by, now())""")
                .param("template", template).param("version", version.version()).param("sha", version.sha256()).param("size", version.sizeBytes())
                .param("files", version.files()).param("source", version.source()).param("note", version.note()).param("by", version.createdBy())
                .update();
            activate(template, version.version());
        });
    }

    public void activate(String template, int version) {
        db.jdbc().sql("UPDATE templates SET active_version = :version WHERE name = :name").param("version", version).param("name", template).update();
    }

    public void delete(String name) {
        db.jdbc().sql("DELETE FROM templates WHERE name = :name").param("name", name).update();
    }
}
