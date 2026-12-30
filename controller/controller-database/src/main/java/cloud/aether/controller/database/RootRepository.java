package cloud.aether.controller.database;

import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.RootGroup;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootState;
import org.springframework.jdbc.core.RowMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Roots, their node agents and logical root groups. */
public final class RootRepository {
    private static final String SELECT = """
        SELECT r.*, n.id AS node_id, n.public_key, n.agent_version, n.protocol_version, n.enrolled_at, n.last_heartbeat,
               (SELECT coalesce(jsonb_agg(m.group_name ORDER BY m.group_name), '[]') FROM root_group_members m WHERE m.root_id = r.id) AS group_names
        FROM roots r JOIN nodes n ON n.root_id = r.id""";
    private static final RowMapper<Root> MAPPER = (row, i) -> new Root(row.getString("id"), row.getString("name"), row.getString("description"),
        row.getString("hostname"), row.getString("public_address"), row.getString("private_address"), row.getString("network"),
        row.getString("region"), Sql.decimal(row, "latitude"), Sql.decimal(row, "longitude"), Sql.strings(row, "tags"),
        Sql.strings(row, "group_names"), row.getInt("priority"), RootState.valueOf(row.getString("state")),
        Sql.read(row, "limits", RootLimits.class), Sql.read(row, "hardware", HardwareInfo.class), Sql.instant(row, "created_at"),
        new Root.Node(row.getString("node_id"), row.getString("public_key"), row.getString("agent_version"), row.getInt("protocol_version"),
            Sql.instant(row, "enrolled_at"), Sql.instant(row, "last_heartbeat")));

    private final Database db;

    public RootRepository(Database db) {
        this.db = db;
    }

    public List<Root> findAll() {
        return db.jdbc().sql(SELECT + " ORDER BY lower(r.name)").query(MAPPER).list();
    }

    public Optional<Root> find(String idOrName) {
        return db.jdbc().sql(SELECT + " WHERE r.id = :key OR lower(r.name) = lower(:key)").param("key", idOrName).query(MAPPER).optional();
    }

    public Optional<Root> findByNode(String nodeId) {
        return db.jdbc().sql(SELECT + " WHERE n.id = :id").param("id", nodeId).query(MAPPER).optional();
    }

    public void insert(Root root) {
        db.inTransaction(() -> {
            db.jdbc().sql("""
                INSERT INTO roots (id, name, description, public_address, private_address, network, region, latitude, longitude, tags, priority,
                                   state, limits, created_at)
                VALUES (:id, :name, :description, :publicAddress, :privateAddress, :network, :region, :latitude, :longitude, :tags, :priority,
                        :state, :limits, :createdAt)""")
                .params(params(root)).param("createdAt", Sql.time(root.createdAt())).update();
            db.jdbc().sql("INSERT INTO nodes (id, root_id) VALUES (:id, :root)").param("id", root.node().id()).param("root", root.id()).update();
            replaceGroups(root);
        });
    }

    /** Updates the fields operators control. */
    public void update(Root root) {
        db.inTransaction(() -> {
            db.jdbc().sql("""
                UPDATE roots SET name = :name, description = :description, public_address = :publicAddress, private_address = :privateAddress,
                    network = :network, region = :region, latitude = :latitude, longitude = :longitude, tags = :tags, priority = :priority,
                    state = :state, limits = :limits WHERE id = :id""").params(params(root)).update();
            replaceGroups(root);
        });
    }

    private static java.util.Map<String, Object> params(Root root) {
        var params = new java.util.HashMap<String, Object>();
        params.put("id", root.id());
        params.put("name", root.name());
        params.put("description", root.description());
        params.put("publicAddress", root.publicAddress());
        params.put("privateAddress", root.privateAddress());
        params.put("network", root.network());
        params.put("region", root.region());
        params.put("latitude", root.latitude());
        params.put("longitude", root.longitude());
        params.put("tags", Sql.json(root.tags()));
        params.put("priority", root.priority());
        params.put("state", root.state().name());
        params.put("limits", Sql.json(root.limits()));
        return params;
    }

    private void replaceGroups(Root root) {
        db.jdbc().sql("DELETE FROM root_group_members WHERE root_id = :id").param("id", root.id()).update();
        for (var group : root.groups()) {
            db.jdbc().sql("INSERT INTO root_group_members (root_id, group_name) VALUES (:id, :group)")
                .param("id", root.id()).param("group", group).update();
        }
    }

    public void updateFacts(String rootId, String hostname, HardwareInfo hardware) {
        db.jdbc().sql("UPDATE roots SET hostname = :hostname, hardware = :hardware WHERE id = :id")
            .param("hostname", hostname).param("hardware", Sql.json(hardware)).param("id", rootId).update();
    }

    public void delete(String rootId) {
        db.jdbc().sql("DELETE FROM roots WHERE id = :id").param("id", rootId).update();
    }

    public void saveEnrollmentToken(String nodeId, String tokenHash, Instant expiresAt) {
        db.inTransaction(() -> {
            // A new token replaces older ones, so a leaked command stops working once another is issued.
            db.jdbc().sql("DELETE FROM enrollment_tokens WHERE node_id = :node OR expires_at < now()").param("node", nodeId).update();
            db.jdbc().sql("INSERT INTO enrollment_tokens (token_hash, node_id, expires_at) VALUES (:hash, :node, :expires)")
                .param("hash", tokenHash).param("node", nodeId).param("expires", Sql.time(expiresAt)).update();
        });
    }

    /** Consumes the token and stores the node's key atomically. Returns the enrolled root, or empty for an unusable token. */
    public Optional<Root> enroll(String tokenHash, String publicKey) {
        return db.inTransaction(() -> db.jdbc()
            .sql("DELETE FROM enrollment_tokens WHERE token_hash = :hash AND expires_at > now() RETURNING node_id")
            .param("hash", tokenHash).query(String.class).optional()
            .flatMap(nodeId -> {
                db.jdbc().sql("UPDATE nodes SET public_key = :key, enrolled_at = now() WHERE id = :id")
                    .param("key", publicKey).param("id", nodeId).update();
                return findByNode(nodeId);
            }));
    }

    public void nodeConnected(String nodeId, String agentVersion, int protocolVersion) {
        db.jdbc().sql("UPDATE nodes SET agent_version = :agent, protocol_version = :protocol, last_heartbeat = now() WHERE id = :id")
            .param("agent", agentVersion).param("protocol", protocolVersion).param("id", nodeId).update();
    }

    public void touchHeartbeats(java.util.Collection<String> nodeIds) {
        if (!nodeIds.isEmpty()) {
            db.jdbc().sql("UPDATE nodes SET last_heartbeat = now() WHERE id IN (:ids)").param("ids", nodeIds).update();
        }
    }

    public List<RootGroup> findGroups() {
        return db.jdbc().sql("""
            SELECT g.name, g.description, (SELECT count(*) FROM root_group_members m WHERE m.group_name = g.name) AS roots
            FROM root_groups g ORDER BY g.name""")
            .query((row, i) -> new RootGroup(row.getString("name"), row.getString("description"), row.getInt("roots"))).list();
    }

    public void saveGroup(String name, String description) {
        db.jdbc().sql("""
            INSERT INTO root_groups (name, description) VALUES (:name, :description)
            ON CONFLICT (name) DO UPDATE SET description = excluded.description""")
            .param("name", name).param("description", description).update();
    }

    public boolean deleteGroup(String name) {
        return db.jdbc().sql("DELETE FROM root_groups WHERE name = :name").param("name", name).update() > 0;
    }
}
