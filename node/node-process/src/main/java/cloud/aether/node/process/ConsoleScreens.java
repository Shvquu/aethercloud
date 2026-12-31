package cloud.aether.node.process;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Consoles of servers as sessions of GNU Screen, for people who are signed in to the machine. A session only shows the console file and
 * writes to the input of the server, so a server neither needs its session nor ends with it. Without screen on the machine there are none.
 */
public final class ConsoleScreens {
    private static final Logger LOG = LoggerFactory.getLogger(ConsoleScreens.class);
    private static final String SCRIPT = resource("console.sh");
    private static final String SETTINGS = resource("screenrc");
    private static final List<Path> TERMINALS = List.of(Path.of("/etc/terminfo"), Path.of("/lib/terminfo"), Path.of("/usr/share/terminfo"));

    /** @param id unique on this machine: the process id of the session, a dot, and the name */
    public record Session(String id, String name) {
    }

    private final Path directory;

    /** @param directory where screen keeps its sockets; nobody else may read it */
    public ConsoleScreens(Path directory) {
        this.directory = directory.toAbsolutePath();
    }

    public static boolean isInstalled() {
        return Stream.of(System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)).anyMatch(d -> !d.isEmpty() && Files.isExecutable(Path.of(d, "screen")));
    }

    /** Sessions that are open now, by name. */
    public List<Session> sessions() throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var sockets = Files.list(directory)) {
            return sockets.map(s -> s.getFileName().toString()).filter(id -> id.matches("\\d{1,18}\\..+"))
                .filter(id -> process(id).isPresent())
                .map(id -> new Session(id, id.substring(id.indexOf('.') + 1))).sorted(Comparator.comparing(Session::name)).toList();
        }
    }

    private static Optional<ProcessHandle> process(String id) {
        return ProcessHandle.of(Long.parseLong(id.substring(0, id.indexOf('.')))).filter(ProcessHandle::isAlive);
    }

    public Optional<Session> find(String name) throws IOException {
        return sessions().stream().filter(s -> s.name().equalsIgnoreCase(name)).findFirst();
    }

    /** Removes what sessions left behind that ended with the machine. */
    public void clean() {
        if (isInstalled() && Files.isDirectory(directory)) {
            try {
                run(List.of("screen", "-wipe"));
            } catch (IOException e) {
                LOG.debug("Cannot remove old screen sessions", e);
            }
        }
    }

    /** Opens the session of a server that has just started. One of its previous run ends. */
    public void open(String name, ServerProcess server, Path console) {
        try {
            for (var session : sessions()) {
                if (session.name().equals(name)) {
                    run(List.of("screen", "-S", session.id(), "-X", "quit"));
                    // Screen answers before it has ended, and until then there would seem to be a session already.
                    process(session.id()).ifPresent(p -> p.onExit().completeOnTimeout(p, 5, TimeUnit.SECONDS).join());
                }
            }
        } catch (IOException e) {
            LOG.debug("Cannot end the previous screen session of {}", name, e);
        }
        ensure(name, server, console);
    }

    /** Opens the session of a server if there is none. A problem with it must not become one of the server. */
    public void ensure(String name, ServerProcess server, Path console) {
        var input = server.input().orElse(null);
        if (input == null || !isInstalled()) {
            return;
        }
        try {
            if (sessions().stream().anyMatch(s -> s.name().equals(name)) || !server.isAlive()) {
                return;
            }
            Files.createDirectories(directory);
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
            // Not between the sockets, where screen would report it.
            var settings = directory.resolveSibling(directory.getFileName() + ".conf");
            Files.writeString(settings, SETTINGS);
            var output = run(List.of("screen", "-U", "-c", settings.toString(), "-dmS", name, "-t", name, "bash", "-c", SCRIPT, "aether-console",
                console.toAbsolutePath().toString(), input.toAbsolutePath().toString(), Long.toString(server.pid())));
            if (!appears(name) && server.isAlive()) {
                LOG.warn("There is no screen session for the console of {}: {}", name, output.isEmpty() ? "screen gave no reason" : output);
            }
        } catch (IOException | UnsupportedOperationException e) {
            LOG.warn("Cannot open a screen session for the console of {}: {}", name, e.toString());
        }
    }

    /** The command returns before the session exists. */
    private boolean appears(String name) throws IOException {
        for (int i = 0; i < 100; i++) {
            if (sessions().stream().anyMatch(s -> s.name().equals(name))) {
                return true;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** Shows a session in the terminal of this process until the user leaves it or it ends. Several people can do that at the same time. */
    public int attach(Session session) throws IOException, InterruptedException {
        var builder = new ProcessBuilder("screen", "-U", "-x", session.id()).inheritIO();
        var environment = builder.environment();
        environment.put("SCREENDIR", directory.toString());
        environment.remove("STY");
        environment.put("TERM", terminal(environment.get("TERM")));
        return builder.start().waitFor();
    }

    /** Screen refuses terminals that the machine does not know, which is common for new terminal programs over SSH. */
    static String terminal(String name) {
        boolean known = name != null && name.matches("[A-Za-z0-9][A-Za-z0-9+._-]*")
            && TERMINALS.stream().anyMatch(d -> Files.exists(d.resolve(name.substring(0, 1)).resolve(name)));
        return known ? name : "xterm-256color";
    }

    /** Runs screen to its end and returns what it printed. A session it opens lives on. */
    private String run(List<String> command) throws IOException {
        var log = Files.createTempFile("aether-screen", ".log");
        try {
            var builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
            var path = builder.environment().get("PATH");
            // Nothing of the agent's environment, which can contain secrets.
            builder.environment().clear();
            builder.environment().putAll(Map.of("PATH", path, "HOME", directory.toString(), "LANG", "C.UTF-8", "TERM", "xterm-256color",
                "SHELL", "/bin/sh", "SCREENDIR", directory.toString()));
            var process = builder.start();
            process.getOutputStream().close();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "no answer";
            }
            return Files.readString(log).strip();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } finally {
            Files.deleteIfExists(log);
        }
    }

    private static String resource(String name) {
        try (var in = ConsoleScreens.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
