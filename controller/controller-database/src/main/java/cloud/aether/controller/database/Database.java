package cloud.aether.controller.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.function.Supplier;

/** The connection pool, schema migrations and transactions. */
public final class Database implements AutoCloseable {
    private final DatabaseConfig config;
    private final HikariDataSource pool;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    public Database(DatabaseConfig config) {
        this.config = config;
        var hikari = new HikariConfig();
        hikari.setPoolName("aether-db");
        hikari.setJdbcUrl(config.url());
        hikari.setUsername(config.username());
        hikari.setPassword(config.password());
        hikari.setMaximumPoolSize(config.poolSize());
        hikari.setConnectionTimeout(10_000);
        hikari.addDataSourceProperty("ApplicationName", "aether-controller");
        hikari.addDataSourceProperty("reWriteBatchedInserts", "true");
        this.pool = new HikariDataSource(hikari);
        this.jdbc = JdbcClient.create(pool);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(pool));
    }

    /** Applies pending migrations. Flyway's lock makes this safe with several controllers. */
    public Database migrate() {
        Flyway.configure().dataSource(pool).load().migrate();
        return this;
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    public <T> T inTransaction(Supplier<T> work) {
        return transactions.execute(status -> work.get());
    }

    public void inTransaction(Runnable work) {
        transactions.executeWithoutResult(status -> work.run());
    }

    public boolean isHealthy() {
        try (var connection = pool.getConnection()) {
            return connection.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    /** Opens a connection outside the pool; leader election holds its lock on one for the whole term. */
    Connection openDedicated() throws SQLException {
        var properties = new Properties();
        properties.setProperty("user", config.username());
        if (config.password() != null) {
            properties.setProperty("password", config.password());
        }
        properties.setProperty("ApplicationName", "aether-leader");
        properties.setProperty("tcpKeepAlive", "true");
        properties.setProperty("socketTimeout", "10");
        properties.setProperty("connectTimeout", "10");
        return DriverManager.getConnection(config.url(), properties);
    }

    @Override
    public void close() {
        pool.close();
    }
}
