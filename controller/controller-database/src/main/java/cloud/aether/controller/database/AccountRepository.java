package cloud.aether.controller.database;

import cloud.aether.api.model.ApiTokenView;
import cloud.aether.api.model.RoleView;
import cloud.aether.api.model.UserView;
import org.springframework.jdbc.core.RowMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Users, roles, sessions and API tokens. */
public final class AccountRepository {
    public record Session(String id, String userId, String userAgent, String ip, Instant createdAt, Instant lastSeenAt, Instant expiresAt) {
    }

    public record Token(ApiTokenView view, String userId) {
    }

    private static final String USER = """
        SELECT u.*, (SELECT coalesce(jsonb_agg(ur.role_name ORDER BY ur.role_name), '[]') FROM user_roles ur WHERE ur.user_id = u.id) AS role_names
        FROM users u""";
    private static final RowMapper<UserView> USER_MAPPER = (row, i) -> new UserView(row.getString("id"), row.getString("username"),
        row.getString("display_name"), Sql.strings(row, "role_names"), row.getBoolean("enabled"), Sql.instant(row, "created_at"),
        Sql.instant(row, "last_login_at"));
    private static final RowMapper<RoleView> ROLE_MAPPER = (row, i) -> new RoleView(row.getString("name"), row.getString("description"),
        Sql.strings(row, "permissions"), row.getBoolean("builtin"));
    private static final RowMapper<Session> SESSION_MAPPER = (row, i) -> new Session(row.getString("id"), row.getString("user_id"),
        row.getString("user_agent"), row.getString("ip"), Sql.instant(row, "created_at"), Sql.instant(row, "last_seen_at"),
        Sql.instant(row, "expires_at"));
    private static final String TOKEN = "SELECT t.*, u.username FROM api_tokens t JOIN users u ON u.id = t.user_id";
    private static final RowMapper<Token> TOKEN_MAPPER = (row, i) -> new Token(new ApiTokenView(row.getString("id"), row.getString("name"),
        row.getString("username"), Sql.strings(row, "scopes"), Sql.strings(row, "allowed_ips"), Sql.instant(row, "created_at"),
        Sql.instant(row, "expires_at"), Sql.instant(row, "last_used_at"), Sql.instant(row, "revoked_at"), null), row.getString("user_id"));

    private final Database db;

    public AccountRepository(Database db) {
        this.db = db;
    }

    public List<UserView> users() {
        return db.jdbc().sql(USER + " ORDER BY lower(u.username)").query(USER_MAPPER).list();
    }

    public Optional<UserView> user(String idOrName) {
        return db.jdbc().sql(USER + " WHERE u.id = :key OR lower(u.username) = lower(:key)").param("key", idOrName).query(USER_MAPPER).optional();
    }

    public Optional<String> passwordHash(String userId) {
        return db.jdbc().sql("SELECT password_hash FROM users WHERE id = :id").param("id", userId).query(String.class).optional();
    }

    public void saveUser(UserView user, String passwordHash) {
        db.inTransaction(() -> {
            db.jdbc().sql("""
                INSERT INTO users (id, username, display_name, password_hash, enabled, created_at)
                VALUES (:id, :username, :display, :hash, :enabled, :created)
                ON CONFLICT (id) DO UPDATE SET username = excluded.username, display_name = excluded.display_name,
                    password_hash = excluded.password_hash, enabled = excluded.enabled""")
                .param("id", user.id()).param("username", user.username()).param("display", user.displayName()).param("hash", passwordHash)
                .param("enabled", user.enabled()).param("created", Sql.time(user.createdAt())).update();
            db.jdbc().sql("DELETE FROM user_roles WHERE user_id = :id").param("id", user.id()).update();
            user.roles().forEach(role -> db.jdbc().sql("INSERT INTO user_roles (user_id, role_name) VALUES (:id, :role)")
                .param("id", user.id()).param("role", role).update());
        });
    }

    public void deleteUser(String id) {
        db.jdbc().sql("DELETE FROM users WHERE id = :id").param("id", id).update();
    }

    /** Enabled accounts holding a role with unrestricted access. */
    public int administrators() {
        return db.jdbc().sql("""
            SELECT count(DISTINCT u.id) FROM users u JOIN user_roles ur ON ur.user_id = u.id JOIN roles r ON r.name = ur.role_name
            WHERE u.enabled AND r.permissions @> '["*"]'""").query(Integer.class).single();
    }

    public List<RoleView> roles() {
        return db.jdbc().sql("SELECT * FROM roles ORDER BY builtin DESC, name").query(ROLE_MAPPER).list();
    }

    public List<RoleView> rolesOf(String userId) {
        return db.jdbc().sql("SELECT r.* FROM roles r JOIN user_roles ur ON ur.role_name = r.name WHERE ur.user_id = :id").param("id", userId)
            .query(ROLE_MAPPER).list();
    }

    public void saveRole(RoleView role) {
        db.jdbc().sql("""
            INSERT INTO roles (name, description, permissions, builtin) VALUES (:name, :description, :permissions, false)
            ON CONFLICT (name) DO UPDATE SET description = excluded.description, permissions = excluded.permissions WHERE NOT roles.builtin""")
            .param("name", role.name()).param("description", role.description()).param("permissions", Sql.json(role.permissions())).update();
    }

    public void deleteRole(String name) {
        db.jdbc().sql("DELETE FROM roles WHERE name = :name AND NOT builtin").param("name", name).update();
    }

    public void insertSession(Session session, String tokenHash) {
        db.inTransaction(() -> {
            db.jdbc().sql("""
                INSERT INTO sessions (id, token_hash, user_id, user_agent, ip, created_at, last_seen_at, expires_at)
                VALUES (:id, :hash, :user, :agent, :ip, :created, :created, :expires)""")
                .param("id", session.id()).param("hash", tokenHash).param("user", session.userId())
                .param("agent", Sql.truncate(session.userAgent(), 300)).param("ip", session.ip()).param("created", Sql.time(session.createdAt()))
                .param("expires", Sql.time(session.expiresAt())).update();
            db.jdbc().sql("UPDATE users SET last_login_at = now() WHERE id = :id").param("id", session.userId()).update();
        });
    }

    public Optional<Session> sessionByHash(String tokenHash) {
        return db.jdbc().sql("SELECT * FROM sessions WHERE token_hash = :hash AND expires_at > now()").param("hash", tokenHash)
            .query(SESSION_MAPPER).optional();
    }

    public List<Session> sessions(String userId) {
        return db.jdbc().sql("SELECT * FROM sessions WHERE user_id = :user AND expires_at > now() ORDER BY last_seen_at DESC").param("user", userId)
            .query(SESSION_MAPPER).list();
    }

    public void touchSession(String id, Instant expiresAt) {
        db.jdbc().sql("UPDATE sessions SET last_seen_at = now(), expires_at = :expires WHERE id = :id").param("expires", Sql.time(expiresAt))
            .param("id", id).update();
    }

    public boolean deleteSession(String userId, String id) {
        return db.jdbc().sql("DELETE FROM sessions WHERE id = :id AND user_id = :user").param("id", id).param("user", userId).update() > 0;
    }

    /** Ends all sessions of the user except {@code keepId}, which may be null. */
    public void deleteSessions(String userId, String keepId) {
        db.jdbc().sql("DELETE FROM sessions WHERE user_id = :user AND (:keep::text IS NULL OR id <> :keep::text)").param("user", userId)
            .param("keep", keepId).update();
    }

    public void deleteExpiredSessions() {
        db.jdbc().sql("DELETE FROM sessions WHERE expires_at < now()").update();
    }

    public void insertToken(ApiTokenView token, String userId, String tokenHash) {
        db.jdbc().sql("""
            INSERT INTO api_tokens (id, name, token_hash, user_id, scopes, allowed_ips, created_at, expires_at)
            VALUES (:id, :name, :hash, :user, :scopes, :ips, :created, :expires)""")
            .param("id", token.id()).param("name", token.name()).param("hash", tokenHash).param("user", userId)
            .param("scopes", Sql.json(token.scopes())).param("ips", Sql.json(token.allowedIps())).param("created", Sql.time(token.createdAt()))
            .param("expires", Sql.time(token.expiresAt())).update();
    }

    public Optional<Token> tokenByHash(String tokenHash) {
        return db.jdbc().sql(TOKEN + " WHERE t.token_hash = :hash AND t.revoked_at IS NULL AND (t.expires_at IS NULL OR t.expires_at > now())")
            .param("hash", tokenHash).query(TOKEN_MAPPER).optional();
    }

    /** Tokens of one user, or of everybody when {@code userId} is null. */
    public List<Token> tokens(String userId) {
        return db.jdbc().sql(TOKEN + " WHERE :user::text IS NULL OR t.user_id = :user::text ORDER BY t.created_at DESC").param("user", userId)
            .query(TOKEN_MAPPER).list();
    }

    public void touchToken(String id) {
        db.jdbc().sql("UPDATE api_tokens SET last_used_at = now() WHERE id = :id").param("id", id).update();
    }

    public void revokeToken(String id) {
        db.jdbc().sql("UPDATE api_tokens SET revoked_at = now() WHERE id = :id AND revoked_at IS NULL").param("id", id).update();
    }
}
