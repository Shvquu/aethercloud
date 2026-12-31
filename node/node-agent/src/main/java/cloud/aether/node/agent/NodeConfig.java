package cloud.aether.node.agent;

import cloud.aether.common.config.Validatable;
import cloud.aether.node.deployment.SoftwareConfig;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Configuration of a node agent ({@code node.yml}).
 *
 * @param controllers            {@code host:port} of every controller; empty uses the address given at enrollment
 * @param dataDirectory          instances, caches and the node's identity
 * @param pluginsDirectory       location of {@code aether-bridge.jar} and {@code aether-proxy.jar}
 * @param templatesDirectory     node-local templates, by default {@code templates} in the data directory
 * @param backupsDirectory       copies of persistent servers, by default {@code backups} in the data directory; best on another disk
 * @param backupMinFreeMb        a backup ends without a result before less space than this is left
 * @param javaHomes              additional Java installations for servers
 * @param stopServersOnShutdown  stop all servers when the agent stops; needed in containers, where they would be killed
 * @param consoleMaxMb           size at which a console file is rotated
 */
public record NodeConfig(List<String> controllers, String dataDirectory, String pluginsDirectory, String templatesDirectory, List<String> javaHomes,
                         SoftwareConfig software, boolean stopServersOnShutdown, int consoleMaxMb,
                         String backupsDirectory, int backupMinFreeMb) implements Validatable {
    public NodeConfig {
        controllers = controllers == null ? List.of() : List.copyOf(controllers);
        dataDirectory = dataDirectory == null ? "/var/lib/aether-node" : dataDirectory;
        pluginsDirectory = pluginsDirectory == null ? "/opt/aether/plugins" : pluginsDirectory;
        javaHomes = javaHomes == null ? List.of() : List.copyOf(javaHomes);
        software = software == null ? SoftwareConfig.defaults() : software;
        consoleMaxMb = consoleMaxMb == 0 ? 32 : consoleMaxMb;
        backupMinFreeMb = backupMinFreeMb == 0 ? 2048 : backupMinFreeMb;
    }

    public Path data() {
        return Path.of(dataDirectory).toAbsolutePath();
    }

    public Path templates() {
        return templatesDirectory == null ? data().resolve("templates") : Path.of(templatesDirectory);
    }

    public Path backups() {
        return backupsDirectory == null ? data().resolve("backups") : Path.of(backupsDirectory).toAbsolutePath();
    }

    /** Sockets of the screen sessions with the consoles of servers. */
    public Path screens() {
        return data().resolve("screens");
    }

    @Override
    public void validate(Consumer<String> problems) {
        for (var controller : controllers) {
            if (!controller.matches("\\S+:\\d{1,5}")) {
                problems.accept("controllers: '" + controller + "' is not host:port");
            }
        }
        if (consoleMaxMb < 1) {
            problems.accept("console-max-mb must be positive");
        }
        if (backupMinFreeMb < 1) {
            problems.accept("backup-min-free-mb must be positive");
        }
        software.validate(problems);
    }
}
