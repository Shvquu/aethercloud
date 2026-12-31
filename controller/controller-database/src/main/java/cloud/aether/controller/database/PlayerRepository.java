package cloud.aether.controller.database;

import cloud.aether.api.model.PlayerSession;
import cloud.aether.api.model.PlayerView;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** History of player visits. */
public final class PlayerRepository {
    private final Database db;

    public PlayerRepository(Database db) {
        this.db = db;
    }

    public void open(PlayerView player) {
        db.jdbc().sql("""
            INSERT INTO player_sessions (uuid, name, proxy_id, proxy_name, last_server, connected_at)
            VALUES (:uuid, :name, :proxyId, :proxy, :server, :at)""")
            .param("uuid", player.uuid()).param("name", player.name()).param("proxyId", player.proxyId()).param("proxy", player.proxyName())
            .param("server", player.serverName()).param("at", Sql.time(player.connectedAt())).update();
    }

    public void moved(UUID uuid, String server) {
        db.jdbc().sql("UPDATE player_sessions SET last_server = :server WHERE uuid = :uuid AND disconnected_at IS NULL")
            .param("server", server).param("uuid", uuid).update();
    }

    public void close(UUID uuid, Instant at) {
        db.jdbc().sql("UPDATE player_sessions SET disconnected_at = :at WHERE uuid = :uuid AND disconnected_at IS NULL")
            .param("at", Sql.time(at)).param("uuid", uuid).update();
    }

    /** Visits that were open when the previous controller stopped; used to rebuild the online list. */
    public List<PlayerView> findOpen() {
        return db.jdbc().sql("SELECT * FROM player_sessions WHERE disconnected_at IS NULL ORDER BY connected_at")
            .query((row, i) -> new PlayerView(row.getObject("uuid", UUID.class), row.getString("name"), row.getString("proxy_id"),
                row.getString("proxy_name"), null, row.getString("last_server"), Sql.instant(row, "connected_at"))).list();
    }

    public List<PlayerSession> history(UUID uuid, String name, int limit) {
        return db.jdbc().sql("""
            SELECT * FROM player_sessions
            WHERE (:uuid::uuid IS NULL OR uuid = :uuid::uuid) AND (:name::text IS NULL OR lower(name) = lower(:name::text))
            ORDER BY connected_at DESC LIMIT :limit""").param("uuid", uuid).param("name", name).param("limit", limit)
            .query((row, i) -> new PlayerSession(row.getObject("uuid", UUID.class), row.getString("name"), row.getString("proxy_name"),
                row.getString("last_server"), Sql.instant(row, "connected_at"), Sql.instant(row, "disconnected_at"))).list();
    }

    public void deleteOlderThan(Duration age) {
        db.jdbc().sql("DELETE FROM player_sessions WHERE disconnected_at < now() - make_interval(secs => :age)").param("age", age.toSeconds()).update();
    }
}
