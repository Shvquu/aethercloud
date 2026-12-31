package cloud.aether.node.deployment;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.minecraft.Compatibility;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.node.process.JavaRuntimes;
import cloud.aether.node.process.ServerProcess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;

/**
 * Obtains server and proxy jars from their official download services and keeps them. Builds are immutable, so a cached
 * one is never downloaded again, and it is the fallback when the service cannot be reached.
 */
public final class SoftwareRepository {
    private static final Logger LOG = LoggerFactory.getLogger(SoftwareRepository.class);

    /**
     * @param version      resolved version, for example of a proxy group that uses {@code latest}
     * @param jvmArguments arguments the jar needs, such as the location of its shared libraries
     */
    public record Software(Path jar, String version, int javaVersion, List<String> jvmArguments) {
    }

    private record Build(String version, int number, String url, String algorithm, String checksum) {
    }

    private final SoftwareConfig config;
    private final Path directory;
    private final JavaRuntimes java;
    private final Downloads downloads;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public SoftwareRepository(SoftwareConfig config, Path directory, JavaRuntimes java) {
        this.config = config;
        this.directory = directory;
        this.java = java;
        this.downloads = new Downloads(config.userAgent());
    }

    /**
     * @param build pinned build number, or null for the newest suitable one
     */
    public Software resolve(SoftwareType type, String version, Integer build) {
        if (type == SoftwareType.CUSTOM) {
            throw new IllegalArgumentException("Custom software comes from templates");
        }
        var name = type.name().toLowerCase(Locale.ROOT);
        var lock = locks.computeIfAbsent(name + version, k -> new ReentrantLock());
        lock.lock();
        try {
            var local = config.localDirectory() == null ? null : Path.of(config.localDirectory(), name + "-" + version + ".jar");
            if (local != null && Files.isRegularFile(local)) {
                // Keyed by size and time, so that a replaced jar gets fresh libraries.
                var key = "local-" + version + "-" + Files.size(local) + "-" + Files.getLastModifiedTime(local).toMillis();
                return prepare(type, version, local, directory.resolve(name).resolve(key));
            }
            var chosen = choose(type, name, version, build);
            var home = directory.resolve(name).resolve(chosen.version() + "-" + chosen.number());
            var jar = home.resolve(name + "-" + chosen.version() + "-" + chosen.number() + ".jar");
            if (!Files.isRegularFile(jar)) {
                downloads.file(chosen.url(), jar, chosen.algorithm(), chosen.checksum());
            }
            return prepare(type, chosen.version(), jar, home);
        } catch (IOException e) {
            throw new AetherException(ErrorCode.INTERNAL, "Cannot prepare " + name + " " + version + ": " + e.getMessage(), e);
        } finally {
            lock.unlock();
        }
    }

    private Build choose(SoftwareType type, String name, String version, Integer build) {
        try {
            return switch (type) {
                case PAPER -> paper(name, version, build, false);
                case VELOCITY -> version.equals("latest") ? latestVelocity(build) : paper(name, version, build, true);
                case PURPUR -> purpur(version, build);
                case CUSTOM -> throw new IllegalArgumentException();
            };
        } catch (AetherException e) {
            var cached = e.code() == ErrorCode.UPSTREAM_FAILED ? cached(name, version, build) : Optional.<Build>empty();
            LOG.warn("The download service for {} is unavailable{}: {}", name, cached.map(c -> ", using cached build " + c.number()).orElse(""), e.getMessage());
            return cached.orElseThrow(() -> e);
        }
    }

    private Optional<Build> cached(String name, String version, Integer build) {
        try (var homes = Files.list(directory.resolve(name))) {
            return homes.map(h -> h.getFileName().toString()).filter(n -> n.matches(".+-\\d+") && !n.startsWith("local-"))
                .map(n -> new Build(n.substring(0, n.lastIndexOf('-')), Integer.parseInt(n.substring(n.lastIndexOf('-') + 1)), null, null, null))
                .filter(b -> (version.equals("latest") || b.version().equals(version)) && (build == null || b.number() == build))
                .filter(b -> Files.isRegularFile(directory.resolve(name).resolve(b.version() + "-" + b.number())
                    .resolve(name + "-" + b.version() + "-" + b.number() + ".jar")))
                .max(Comparator.comparingInt(Build::number));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** @param anyChannel accept other channels when there is no stable build */
    private Build paper(String project, String version, Integer build, boolean anyChannel) {
        var builds = StreamSupport.stream(downloads.json(config.paperApi() + "/projects/" + project + "/versions/" + version + "/builds").spliterator(), false)
            .filter(b -> b.path("downloads").has("server:default")).map(b -> new Object() {
                final String channel = b.path("channel").asString("");
                final Build value = new Build(version, b.path("id").asInt(), b.path("downloads").path("server:default").path("url").asString(""), "SHA-256",
                    b.path("downloads").path("server:default").path("checksums").path("sha256").asString(""));
            }).sorted(Comparator.comparing(b -> -b.value.number())).toList();
        Predicate<String> stable = channel -> channel.equals("STABLE") || channel.equals("RECOMMENDED");
        if (build != null) {
            return builds.stream().map(b -> b.value).filter(b -> b.number() == build).findFirst()
                .orElseThrow(() -> AetherException.notFound("Build " + build + " of " + project, version));
        }
        return builds.stream().filter(b -> stable.test(b.channel)).findFirst()
            .or(() -> anyChannel || config.allowExperimental() ? builds.stream().findFirst() : Optional.empty()).map(b -> b.value)
            .orElseThrow(() -> new AetherException(ErrorCode.UNSUPPORTED, "There is no stable build of " + project + " " + version
                + "; set software.allow-experimental or pin a build to use another one"));
    }

    private Build latestVelocity(Integer build) {
        var versions = new ArrayList<String>();
        downloads.json(config.paperApi() + "/projects/velocity/versions").path("versions")
            .forEach(v -> versions.add(v.path("version").path("id").asString("")));
        // Newest first; a release line without builds is skipped.
        for (var version : versions) {
            if (version.matches("\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?")) {
                try {
                    return paper("velocity", version, build, true);
                } catch (AetherException e) {
                    if (e.code() == ErrorCode.UPSTREAM_FAILED) {
                        throw e;
                    }
                }
            }
        }
        throw AetherException.notFound("Velocity build", "latest");
    }

    private Build purpur(String version, Integer build) {
        var base = config.purpurApi() + "/purpur/" + version;
        int number = build != null ? build : Integer.parseInt(downloads.json(base).path("builds").path("latest").asString("0"));
        var details = downloads.json(base + "/" + number);
        if (!"SUCCESS".equalsIgnoreCase(details.path("result").asString("SUCCESS"))) {
            throw new AetherException(ErrorCode.UNSUPPORTED, "Purpur build " + number + " for " + version + " is not usable");
        }
        // Purpur publishes MD5 only; the connection itself is protected by TLS.
        return new Build(version, number, base + "/" + number + "/download", "MD5", details.path("md5").asString(""));
    }

    /**
     * Paper's jar unpacks and patches the vanilla server on its first start. Doing that once per build and sharing the
     * result saves every dynamic instance half a minute and hundreds of megabytes.
     */
    private Software prepare(SoftwareType type, String version, Path jar, Path home) throws IOException {
        int javaVersion = Compatibility.requiredJava(type, version);
        if (type.isProxy()) {
            return new Software(jar, version, javaVersion, List.of());
        }
        var runtime = home.resolve("runtime").toAbsolutePath();
        var marker = home.resolve("prepared");
        var arguments = List.of("-DbundlerRepoDir=" + runtime);
        if (!Files.exists(marker)) {
            Files.createDirectories(runtime);
            LOG.info("Preparing {} {}; this happens once per build", type, version);
            var console = home.resolve("prepare.log");
            var command = new ArrayList<>(List.of(java.executable(javaVersion).toString()));
            command.addAll(ServerProcess.UTF8_ARGUMENTS);
            command.addAll(arguments);
            command.addAll(List.of("-Dpaperclip.patchonly=true", "-jar", jar.toAbsolutePath().toString()));
            var process = ServerProcess.launch(new ServerProcess.Launch(command, runtime, console, null, Map.of()));
            try {
                var exit = process.onExit().get(10, TimeUnit.MINUTES);
                if (exit.exitCode() != 0) {
                    var output = Files.readAllLines(console);
                    throw new IOException("unpacking failed with exit code " + exit.exitCode() + ": "
                        + String.join(" | ", output.subList(Math.max(0, output.size() - 5), output.size())));
                }
                Files.writeString(marker, version);
            } catch (InterruptedException e) {
                process.kill();
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            } catch (TimeoutException e) {
                process.kill();
                throw new IOException("unpacking did not finish within 10 minutes");
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IOException(e.getCause());
            }
        }
        return new Software(jar, version, javaVersion, arguments);
    }
}
