package cloud.aether.node.process;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * A server or proxy process. It is independent of the agent: when the agent restarts, the process keeps running and is
 * adopted again through its process id and start time.
 */
public final class ServerProcess {
    private static final Logger LOG = LoggerFactory.getLogger(ServerProcess.class);
    /** Variables passed on from the agent. Everything else could contain the agent's secrets. */
    private static final List<String> INHERITED = List.of("PATH", "HOME", "LANG", "LC_ALL", "TZ", "TMPDIR", "SYSTEMROOT", "HTTPS_PROXY", "HTTP_PROXY", "NO_PROXY");

    /** JVM arguments that make console input and output UTF-8 whatever the locale of the service is. */
    public static final List<String> UTF8_ARGUMENTS = List.of("-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
        "-Dstdin.encoding=UTF-8");

    /**
     * @param command     program and arguments; never interpreted by a shell
     * @param environment additional variables
     */
    public record Launch(List<String> command, Path directory, Path console, Map<String, String> environment) {
    }

    /**
     * @param exitCode null when the process was adopted, because only its parent learns the code
     */
    public record Exit(Integer exitCode) {
    }

    private final ProcessHandle handle;
    private final Instant startedAt;
    private final OutputStream input;
    private final CompletableFuture<Exit> exit;

    private ServerProcess(ProcessHandle handle, Instant startedAt, OutputStream input, CompletableFuture<Exit> exit) {
        this.handle = handle;
        this.startedAt = startedAt;
        this.input = input;
        this.exit = exit;
    }

    public static ServerProcess launch(Launch launch) throws IOException {
        Files.createDirectories(launch.console().toAbsolutePath().getParent());
        Files.deleteIfExists(launch.console());
        Files.createFile(launch.console());
        var builder = new ProcessBuilder(launch.command()).directory(launch.directory().toFile()).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(launch.console().toFile()));
        var environment = builder.environment();
        var inherited = Map.copyOf(environment);
        environment.clear();
        INHERITED.stream().filter(inherited::containsKey).forEach(name -> environment.put(name, inherited.get(name)));
        environment.putAll(launch.environment());
        var process = builder.start();
        preferForOutOfMemory(process.pid());
        var startedAt = process.info().startInstant().orElseGet(Instant::now);
        return new ServerProcess(process.toHandle(), startedAt, process.getOutputStream(), process.onExit().thenApply(p -> new Exit(p.exitValue())));
    }

    /** When the machine runs out of memory, Linux should end a server, which is restarted, rather than the agent that looks after all of them. */
    private static void preferForOutOfMemory(long pid) {
        try {
            Files.writeString(Path.of("/proc/" + pid + "/oom_score_adj"), "300");
        } catch (IOException e) {
            LOG.debug("Cannot set the memory priority of process {}", pid, e);
        }
    }

    /** Finds a process that was started by an earlier run of the agent. Empty when it has ended or the id was reused. */
    public static Optional<ServerProcess> adopt(long pid, Instant startedAt) {
        return ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
            .filter(h -> h.info().startInstant().map(s -> Duration.between(s, startedAt).abs().toMillis() < 1000).orElse(false))
            .map(h -> new ServerProcess(h, startedAt, null, h.onExit().thenApply(p -> new Exit(null))));
    }

    public long pid() {
        return handle.pid();
    }

    public Instant startedAt() {
        return startedAt;
    }

    public boolean isAlive() {
        return handle.isAlive();
    }

    public CompletableFuture<Exit> onExit() {
        return exit;
    }

    /** Writes a console line. Returns false when the agent does not own the input, which is the case after adoption. */
    public synchronized boolean writeLine(String line) {
        if (input == null || !handle.isAlive()) {
            return false;
        }
        try {
            input.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            input.flush();
            return true;
        } catch (IOException e) {
            LOG.debug("Writing to process {} failed", handle.pid(), e);
            return false;
        }
    }

    /** Asks the operating system to end the process, which runs its shutdown hooks. */
    public void terminate() {
        handle.destroy();
    }

    /** Ends the process and its children at once. */
    public void kill() {
        var family = new ArrayList<>(handle.descendants().toList());
        handle.destroyForcibly();
        family.forEach(ProcessHandle::destroyForcibly);
    }
}
