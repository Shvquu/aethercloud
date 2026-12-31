package cloud.aether.controller.api;

import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.config.ConfigException;
import cloud.aether.common.config.ConfigLoader;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Starts a controller: {@code aether-controller [--config <file>]}. With {@code --health} it asks the running controller with the
 * same configuration for its state instead, and ends with 0 if that works.
 */
public final class ControllerMain {
    private ControllerMain() {
    }

    public static void main(String[] args) {
        var file = System.getenv().getOrDefault("AETHER_CONFIG_FILE", "/etc/aether/controller.yml");
        boolean health = false;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--version")) {
                System.out.println("aether-controller " + AetherVersion.current());
                return;
            }
            if (args[i].equals("--config") && i + 1 < args.length) {
                file = args[++i];
            } else if (args[i].equals("--health")) {
                health = true;
            } else {
                System.err.println("Usage: aether-controller [--config <file>] [--health] [--version]");
                System.exit(2);
            }
        }
        try {
            var config = new ConfigLoader("AETHER_CONTROLLER", System.getenv()).load(Path.of(file), ControllerConfig.class);
            if (health) {
                System.exit(HealthCheck.run(config.http()));
            }
            System.setProperty("aether.log.dir", config.data().resolve("logs").toString());
            start(config);
        } catch (ConfigException e) {
            System.err.println(e.getMessage());
            System.exit(78);
        } catch (RuntimeException e) {
            System.err.println("The controller cannot start: " + AetherException.describe(e));
            e.printStackTrace();
            System.exit(1);
        }
    }

    public static ConfigurableApplicationContext start(ControllerConfig config) {
        var application = new SpringApplication(ControllerApplication.class);
        application.setWebApplicationType(WebApplicationType.SERVLET);
        application.setBannerMode(Banner.Mode.OFF);
        application.addInitializers(context -> ((org.springframework.context.support.GenericApplicationContext) context)
            .registerBean(ControllerConfig.class, () -> config));
        // AETHER has its own configuration file; these are the only settings Spring gets.
        Map<String, Object> properties = new HashMap<>(Map.of(
            "server.address", config.http().bind(),
            "server.port", config.http().port() < 0 ? 0 : config.http().port(),
            "server.shutdown", "graceful",
            "server.error.whitelabel.enabled", "false",
            "server.server-header", "",
            "spring.threads.virtual.enabled", "true",
            "spring.servlet.multipart.enabled", "false",
            "server.compression.enabled", "true",
            "spring.web.resources.add-mappings", "false",
            "logging.config", "classpath:aether-logback.xml"));
        if (config.http().tls()) {
            properties.put("server.ssl.certificate", Path.of(config.http().certificate()).toUri().toString());
            properties.put("server.ssl.certificate-private-key", Path.of(config.http().key()).toUri().toString());
        }
        application.setDefaultProperties(properties);
        return application.run();
    }
}
