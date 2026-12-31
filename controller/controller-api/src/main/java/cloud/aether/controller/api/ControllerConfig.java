package cloud.aether.controller.api;

import cloud.aether.common.config.Validatable;
import cloud.aether.controller.core.CoreConfig;
import cloud.aether.controller.database.DatabaseConfig;
import cloud.aether.controller.security.SecurityConfig;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Configuration of a controller ({@code controller.yml}).
 *
 * @param id               name of this controller in logs and status, by default the host name
 * @param dataDirectory    keys and template archives; controllers of one cluster share it
 * @param dashboard        directory with the built dashboard
 * @param modulesDirectory directory with module jars
 */
public record ControllerConfig(String id, String dataDirectory, String dashboard, String modulesDirectory, Http http, Nodes nodes, DatabaseConfig database,
                               Redis redis, CoreConfig cluster, SecurityConfig security) implements Validatable {
    /**
     * HTTP server for the API and the dashboard.
     *
     * @param certificate PEM certificate chain; with {@code key} it enables HTTPS
     * @param key         PEM private key
     */
    public record Http(String bind, int port, String certificate, String key) {
        public Http {
            bind = bind == null ? "127.0.0.1" : bind;
            port = port == 0 ? 7400 : port;
        }

        boolean tls() {
            return certificate != null;
        }
    }

    /**
     * Endpoint for node agents.
     *
     * @param advertise        {@code host:port} under which nodes reach this controller, used in enrollment commands
     * @param keystorePassword password of the TLS key store in the data directory
     */
    public record Nodes(String bind, int port, String advertise, String keystorePassword) {
        public Nodes {
            bind = bind == null ? "0.0.0.0" : bind;
            port = port == 0 ? 7420 : port;
        }

        @Override
        public String toString() {
            return "Nodes[" + bind + ":" + port + ", advertise=" + advertise + "]";
        }
    }

    /** Optional. Publishes events for external consumers and for WebSocket clients that are connected to a standby controller. */
    public record Redis(String url) {
        @Override
        public String toString() {
            return "Redis[]";
        }
    }

    public ControllerConfig {
        dataDirectory = dataDirectory == null ? "/var/lib/aether-controller" : dataDirectory;
        dashboard = dashboard == null ? "/opt/aether/dashboard" : dashboard;
        modulesDirectory = modulesDirectory == null ? "/opt/aether/modules" : modulesDirectory;
        http = http == null ? new Http(null, 0, null, null) : http;
        nodes = nodes == null ? new Nodes(null, 0, null, null) : nodes;
        cluster = cluster == null ? CoreConfig.defaults() : cluster;
        security = security == null ? SecurityConfig.defaults() : security;
    }

    public Path data() {
        return Path.of(dataDirectory).toAbsolutePath();
    }

    @Override
    public void validate(Consumer<String> problems) {
        if (database == null) {
            problems.accept("database is missing: set database.url, database.username and database.password");
        } else {
            database.validate(problems);
        }
        if ((http.certificate() == null) != (http.key() == null)) {
            problems.accept("http.certificate and http.key belong together");
        }
        if (nodes.advertise() != null && !nodes.advertise().matches("\\S+:\\d{1,5}")) {
            problems.accept("nodes.advertise must be host:port");
        }
        cluster.validate(problems);
        security.validate(problems);
    }
}
