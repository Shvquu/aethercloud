package cloud.aether.controller.database;

import cloud.aether.common.util.Ids;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * A fresh, migrated database per test class. Uses the server from {@code AETHER_TEST_DB_URL}
 * ({@code jdbc:postgresql://host/db?user=..&password=..}, needs CREATEDB) or starts an embedded PostgreSQL.
 */
public final class TestDatabase implements AutoCloseable {
    private static EmbeddedPostgres embedded;
    private final String adminUrl;
    private final String name = Ids.next("t").toLowerCase(java.util.Locale.ROOT);
    private final Database database;

    public TestDatabase() {
        try {
            adminUrl = adminUrl();
            execute("CREATE DATABASE " + name);
            database = new Database(config()).migrate();
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("No test database available", e);
        }
    }

    private static synchronized String adminUrl() throws IOException {
        var configured = System.getenv("AETHER_TEST_DB_URL");
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        if (embedded == null) {
            embedded = EmbeddedPostgres.start();
        }
        return embedded.getJdbcUrl("postgres", "postgres");
    }

    public Database database() {
        return database;
    }

    public DatabaseConfig config() {
        int query = adminUrl.indexOf('?');
        var base = adminUrl.substring(0, adminUrl.lastIndexOf('/', query) + 1);
        String user = null;
        String password = null;
        for (var part : adminUrl.substring(query + 1).split("&")) {
            if (part.startsWith("user=")) {
                user = part.substring(5);
            } else if (part.startsWith("password=")) {
                password = part.substring(9);
            }
        }
        return new DatabaseConfig(base + name, user, password, 4);
    }

    private void execute(String sql) throws SQLException {
        try (var connection = DriverManager.getConnection(adminUrl); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    @Override
    public void close() {
        database.close();
        try {
            execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
