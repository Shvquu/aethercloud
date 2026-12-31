package cloud.aether.controller.database;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Server and proxy groups with their scaling state. */
public final class GroupRepository {
    /**
     * @param target       number of instances the autoscaler currently wants
     * @param lastActionAt when the target last changed
     */
    public record Scaling(int target, Instant lastActionAt) {
    }

    private final Database db;

    public GroupRepository(Database db) {
        this.db = db;
    }

    public List<GroupSpec> findAll() {
        return db.jdbc().sql("SELECT spec FROM groups ORDER BY lower(name)").query((row, i) -> Sql.read(row, "spec", GroupSpec.class)).list();
    }

    public List<GroupSpec> findAll(InstanceKind kind) {
        return findAll().stream().filter(g -> g.kind() == kind).toList();
    }

    public Optional<GroupSpec> find(String name) {
        return db.jdbc().sql("SELECT spec FROM groups WHERE lower(name) = lower(:name)").param("name", name)
            .query((row, i) -> Sql.read(row, "spec", GroupSpec.class)).optional();
    }

    public void insert(GroupSpec spec) {
        db.jdbc().sql("INSERT INTO groups (name, kind, spec, created_at, updated_at) VALUES (:name, :kind, :spec, now(), now())")
            .param("name", spec.name()).param("kind", spec.kind().name()).param("spec", Sql.json(spec)).update();
    }

    public void update(GroupSpec spec) {
        db.jdbc().sql("UPDATE groups SET spec = :spec, updated_at = now() WHERE name = :name")
            .param("name", spec.name()).param("spec", Sql.json(spec)).update();
    }

    public void delete(String name) {
        db.jdbc().sql("DELETE FROM groups WHERE name = :name").param("name", name).update();
    }

    public Optional<Scaling> scaling(String name) {
        return db.jdbc().sql("SELECT target, last_action_at FROM group_scaling WHERE group_name = :name").param("name", name)
            .query((row, i) -> new Scaling(row.getInt("target"), Sql.instant(row, "last_action_at"))).optional();
    }

    public void saveScaling(String name, Scaling scaling) {
        db.jdbc().sql("""
            INSERT INTO group_scaling (group_name, target, last_action_at) VALUES (:name, :target, :at)
            ON CONFLICT (group_name) DO UPDATE SET target = excluded.target, last_action_at = excluded.last_action_at""")
            .param("name", name).param("target", scaling.target()).param("at", Sql.time(scaling.lastActionAt())).update();
    }
}
