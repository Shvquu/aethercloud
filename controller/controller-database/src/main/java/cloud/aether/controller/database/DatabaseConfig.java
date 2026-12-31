package cloud.aether.controller.database;

import cloud.aether.common.config.Validatable;

import java.util.function.Consumer;

/** Connection to PostgreSQL. */
public record DatabaseConfig(String url, String username, String password, int poolSize) implements Validatable {
    public DatabaseConfig {
        url = url == null ? "jdbc:postgresql://localhost:5432/aether" : url;
        username = username == null ? "aether" : username;
        poolSize = poolSize == 0 ? 16 : poolSize;
    }

    @Override
    public void validate(Consumer<String> problems) {
        if (!url.startsWith("jdbc:postgresql:")) {
            problems.accept("database.url must be a jdbc:postgresql URL");
        }
        if (poolSize < 2) {
            problems.accept("database.pool-size must be at least 2");
        }
    }

    @Override
    public String toString() {
        return "DatabaseConfig[url=" + url + ", username=" + username + "]";
    }
}
