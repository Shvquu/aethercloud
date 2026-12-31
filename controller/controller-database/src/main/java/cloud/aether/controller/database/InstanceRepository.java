package cloud.aether.controller.database;

import cloud.aether.api.model.CrashReport;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.common.minecraft.SoftwareType;
import org.springframework.jdbc.core.RowMapper;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

/** Instances and their crash history. */
public final class InstanceRepository {
    private static final RowMapper<Instance> MAPPER = (row, i) -> new Instance(row.getString("id"), row.getString("name"),
        InstanceKind.valueOf(row.getString("kind")), row.getString("group_name"), SoftwareType.valueOf(row.getString("software")),
        row.getString("version"), row.getString("root_id"), row.getBoolean("pinned_root"), InstanceState.valueOf(row.getString("state")),
        Instance.Desired.valueOf(row.getString("desired")), row.getBoolean("persistent"), row.getBoolean("maintenance"), row.getInt("port"),
        row.getInt("memory_mb"), row.getInt("ram_limit_mb"), row.getDouble("cpu_limit"), row.getInt("disk_mb"), row.getInt("crashes"),
        row.getString("last_error"), Sql.instant(row, "not_before"), Sql.instant(row, "created_at"), Sql.instant(row, "started_at"),
        Sql.instant(row, "stopped_at"), Sql.instant(row, "state_since"));
    private static final RowMapper<CrashReport> CRASH_MAPPER = (row, i) -> new CrashReport(row.getString("id"), row.getString("instance_id"),
        row.getString("instance_name"), row.getString("group_name"), row.getString("root_id"), Sql.integer(row, "exit_code"),
        row.getString("reason"), Sql.strings(row, "log_tail"), Sql.instant(row, "at"));

    private final Database db;

    public InstanceRepository(Database db) {
        this.db = db;
    }

    public List<Instance> findAll() {
        return db.jdbc().sql("SELECT * FROM instances ORDER BY group_name, length(name), name").query(MAPPER).list();
    }

    public List<Instance> findByRoot(String rootId) {
        return db.jdbc().sql("SELECT * FROM instances WHERE root_id = :root ORDER BY name").param("root", rootId).query(MAPPER).list();
    }

    public List<Instance> findByGroup(String group) {
        return db.jdbc().sql("SELECT * FROM instances WHERE group_name = :group ORDER BY length(name), name").param("group", group)
            .query(MAPPER).list();
    }

    public Optional<Instance> find(String idOrName) {
        return db.jdbc().sql("SELECT * FROM instances WHERE id = :key OR lower(name) = lower(:key)").param("key", idOrName)
            .query(MAPPER).optional();
    }

    /** Inserts or replaces the row. Callers hold the instance's lock, see InstanceService. */
    public void save(Instance instance) {
        var params = new HashMap<String, Object>();
        params.put("id", instance.id());
        params.put("name", instance.name());
        params.put("kind", instance.kind().name());
        params.put("group", instance.group());
        params.put("software", instance.software().name());
        params.put("version", instance.version());
        params.put("root", instance.rootId());
        params.put("pinned", instance.pinnedRoot());
        params.put("state", instance.state().name());
        params.put("desired", instance.desired().name());
        params.put("persistent", instance.persistent());
        params.put("maintenance", instance.maintenance());
        params.put("port", instance.port());
        params.put("memory", instance.memoryMb());
        params.put("ram", instance.ramLimitMb());
        params.put("cpu", instance.cpuLimit());
        params.put("disk", instance.diskMb());
        params.put("crashes", instance.crashes());
        params.put("error", Sql.truncate(instance.lastError(), 2000));
        params.put("notBefore", Sql.time(instance.notBefore()));
        params.put("created", Sql.time(instance.createdAt()));
        params.put("started", Sql.time(instance.startedAt()));
        params.put("stopped", Sql.time(instance.stoppedAt()));
        params.put("since", Sql.time(instance.stateSince()));
        db.jdbc().sql("""
            INSERT INTO instances (id, name, kind, group_name, software, version, root_id, pinned_root, state, desired, persistent, maintenance, port,
                memory_mb, ram_limit_mb, cpu_limit, disk_mb, crashes, last_error, not_before, created_at, started_at, stopped_at, state_since)
            VALUES (:id, :name, :kind, :group, :software, :version, :root, :pinned, :state, :desired, :persistent, :maintenance, :port, :memory, :ram,
                :cpu, :disk, :crashes, :error, :notBefore, :created, :started, :stopped, :since)
            ON CONFLICT (id) DO UPDATE SET version = excluded.version, root_id = excluded.root_id, pinned_root = excluded.pinned_root,
                state = excluded.state, desired = excluded.desired, persistent = excluded.persistent,
                maintenance = excluded.maintenance, port = excluded.port,
                memory_mb = excluded.memory_mb, ram_limit_mb = excluded.ram_limit_mb, cpu_limit = excluded.cpu_limit, crashes = excluded.crashes,
                last_error = excluded.last_error, not_before = excluded.not_before, started_at = excluded.started_at,
                stopped_at = excluded.stopped_at, state_since = excluded.state_since""").params(params).update();
    }

    public boolean delete(String id) {
        return db.jdbc().sql("DELETE FROM instances WHERE id = :id").param("id", id).update() > 0;
    }

    public void insertCrash(CrashReport crash) {
        db.jdbc().sql("""
            INSERT INTO crash_reports (id, instance_id, instance_name, group_name, root_id, exit_code, reason, log_tail, at)
            VALUES (:id, :instance, :name, :group, :root, :exit, :reason, :log, :at)""")
            .param("id", crash.id()).param("instance", crash.instanceId()).param("name", crash.instanceName()).param("group", crash.group())
            .param("root", crash.rootId()).param("exit", crash.exitCode()).param("reason", Sql.truncate(crash.reason(), 2000))
            .param("log", Sql.json(crash.logTail())).param("at", Sql.time(crash.at())).update();
    }

    public List<CrashReport> findCrashes(String instanceId, int limit) {
        return db.jdbc().sql("SELECT * FROM crash_reports WHERE :id::text IS NULL OR instance_id = :id::text ORDER BY at DESC LIMIT :limit")
            .param("id", instanceId).param("limit", limit).query(CRASH_MAPPER).list();
    }

    public void deleteCrashesOlderThan(Duration age) {
        db.jdbc().sql("DELETE FROM crash_reports WHERE at < now() - make_interval(secs => :age)").param("age", age.toSeconds()).update();
    }
}
