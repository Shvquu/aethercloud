package cloud.aether.node.process;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Java installations on this machine. Minecraft 1.21.x and 26.x need different releases, so a node can offer several and
 * each server gets the oldest one that satisfies it.
 */
public final class JavaRuntimes {
    private static final Logger LOG = LoggerFactory.getLogger(JavaRuntimes.class);

    private final TreeMap<Integer, Path> homes = new TreeMap<>();

    private JavaRuntimes() {
    }

    /** Looks at {@code configured} homes first, then at the usual installation directories and the agent's own runtime. */
    public static JavaRuntimes discover(List<Path> configured) {
        var runtimes = new JavaRuntimes();
        for (var home : configured) {
            if (!runtimes.add(home)) {
                LOG.warn("{} is not a Java installation", home);
            }
        }
        for (var directory : List.of(Path.of("/usr/lib/jvm"), Path.of("/opt/java"), Path.of(System.getProperty("user.home", "/"), ".sdkman/candidates/java"))) {
            children(directory).forEach(runtimes::add);
        }
        runtimes.add(Path.of(System.getProperty("java.home")));
        LOG.info("Java runtimes: {}", runtimes.homes);
        return runtimes;
    }

    private static List<Path> children(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var entries = Files.list(directory)) {
            return entries.sorted().toList();
        } catch (IOException e) {
            LOG.debug("Cannot list {}", directory, e);
            return new ArrayList<>();
        }
    }

    private boolean add(Path home) {
        var release = home.resolve("release");
        if (!Files.isExecutable(home.resolve("bin/java")) || !Files.isRegularFile(release)) {
            return false;
        }
        var properties = new Properties();
        try (var in = Files.newInputStream(release)) {
            properties.load(in);
        } catch (IOException e) {
            return false;
        }
        var version = properties.getProperty("JAVA_VERSION", "").replace("\"", "");
        try {
            homes.putIfAbsent(Integer.parseInt(version.split("[.+-]")[0]), home);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** The {@code java} executable of the oldest runtime with at least the given feature release. */
    public Path executable(int minimum) {
        var match = homes.ceilingEntry(minimum);
        if (match == null) {
            throw new AetherException(ErrorCode.UNSUPPORTED, "Java " + minimum + " or newer is required but this root only has "
                + homes.keySet() + "; install it or add it to java-homes in node.yml");
        }
        return match.getValue().resolve("bin/java");
    }

    public List<Integer> versions() {
        return List.copyOf(homes.keySet());
    }
}
