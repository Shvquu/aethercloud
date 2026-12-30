package cloud.aether.common.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfigLoaderTest {
    record Database(String url, String password, int poolSize) {
        Database {
            poolSize = poolSize == 0 ? 10 : poolSize;
        }
    }

    record Sample(Database database, List<String> hosts, boolean enabled) implements Validatable {
        @Override
        public void validate(Consumer<String> problems) {
            if (database == null || database.url() == null) {
                problems.accept("database.url is required");
            }
            if (hosts == null) {
                problems.accept("hosts is required");
            }
        }
    }

    @Test
    void environmentOverridesFileAndPlaceholdersResolve(@TempDir Path dir) throws Exception {
        var secret = Files.writeString(dir.resolve("pw"), "s3cret\n");
        var loader = new ConfigLoader("AETHER", Map.of(
            "AETHER_DATABASE__POOL_SIZE", "25", "AETHER_HOSTS", "[a, b]", "AETHER_ENABLED", "true", "DB", "jdbc:x"));
        var config = loader.parse("""
            database:
              url: ${env:DB}
              password: ${file:%s}
              pool-size: 3
            """.formatted(secret.toString().replace("\\", "/")), Sample.class, "test");
        assertThat(config).isEqualTo(new Sample(new Database("jdbc:x", "s3cret", 25), List.of("a", "b"), true));
    }

    @Test
    void reportsAllProblemsAndRejectsUnknownKeys() {
        var loader = new ConfigLoader("AETHER", Map.of());
        assertThatThrownBy(() -> loader.parse("", Sample.class, "c.yml"))
            .hasMessageContaining("database.url is required").hasMessageContaining("hosts is required");
        assertThatThrownBy(() -> loader.parse("databse: {}", Sample.class, "c.yml")).isInstanceOf(ConfigException.class);
        assertThatThrownBy(() -> loader.parse("hosts: ${env:MISSING}", Sample.class, "c.yml")).hasMessageContaining("MISSING");
    }
}
