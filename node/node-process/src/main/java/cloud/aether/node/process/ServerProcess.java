package cloud.aether.node.process;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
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
     * @param input       where to create the named pipe that the process reads its console input from, or null if nobody else writes to it
     * @param environment additional variables
     */
    public record Launch(List<String> command, Path directory, Path console, Path input, Map<String, String> environment) {
    }

    /**
     * @param exitCode null when the process was adopted, because only its parent learns the code
     */
    public record Exit(Integer exitCode) {
    }

    private final ProcessHandle handle;
    private final Instant startedAt;
    /** The named pipe behind {@code input}, or null if only the agent that started the process can write to it. */
    private final Path pipe;
    private final OutputStream input;
    private final CompletableFuture<Exit> exit;

    private ServerProcess(ProcessHandle handle, Instant startedAt, Path pipe, OutputStream input, CompletableFuture<Exit> exit) {
        this.handle = handle;
        this.startedAt = startedAt;
        this.pipe = pipe;
        this.input = input;
        this.exit = exit;
        if (pipe != null) {
            exit.whenComplete((e, error) -> close(input));
        }
    }

    public static ServerProcess launch(Launch launch) throws IOException {
        Files.createDirectories(launch.console().toAbsolutePath().getParent());
        Files.deleteIfExists(launch.console());
        Files.createFile(launch.console());
        var pipe = launch.input() != null && createPipe(launch.input()) ? launch.input().toAbsolutePath() : null;
        // Held open from before the start, so that nothing is lost that is written before the process opens it.
        var input = pipe == null ? null : openPipe(pipe);
        try {
            return start(launch, pipe, input);
        } catch (IOException | RuntimeException e) {
            close(input);
            throw e;
        }
    }

    private static ServerProcess start(Launch launch, Path pipe, OutputStream input) throws IOException {
        var command = new ArrayList<String>();
        if (pipe != null) {
            // Java cannot open a file for reading and writing as the input of a process. That way the process never sees the end of
            // its input, whoever stops writing. The shell is replaced by the program and does not look at its arguments.
            command.addAll(List.of("/bin/sh", "-c", "exec \"$@\" <> \"$0\"", pipe.toString()));
        }
        command.addAll(launch.command());
        var builder = new ProcessBuilder(command).directory(launch.directory().toFile()).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(launch.console().toFile()));
        var environment = builder.environment();
        var inherited = Map.copyOf(environment);
        environment.clear();
        INHERITED.stream().filter(inherited::containsKey).forEach(name -> environment.put(name, inherited.get(name)));
        environment.putAll(launch.environment());
        var process = builder.start();
        preferForOutOfMemory(process.pid());
        var startedAt = process.info().startInstant().orElseGet(Instant::now);
        return new ServerProcess(process.toHandle(), startedAt, pipe, input == null ? process.getOutputStream() : input, process.onExit().thenApply(p -> new Exit(p.exitValue())));
    }

    /** Whether there is a new named pipe. Not every system and file system has them. */
    private static boolean createPipe(Path file) throws IOException {
        Files.deleteIfExists(file);
        try {
            var process = new ProcessBuilder("mkfifo", "-m", "600", file.toString()).redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            if (process.waitFor() == 0) {
                return true;
            }
        } catch (IOException e) {
            LOG.debug("mkfifo cannot be run", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        LOG.warn("Cannot create the named pipe {}. After a restart of the agent, commands reach the server only through its plugin", file);
        return false;
    }

    /** For writing. Opened for both directions, because opening it for one waits for the other side. */
    private static OutputStream openPipe(Path pipe) throws IOException {
        return new FileOutputStream(new RandomAccessFile(pipe.toFile(), "rw").getFD());
    }

    private static void close(OutputStream stream) {
        try {
            if (stream != null) {
                stream.close();
            }
        } catch (IOException e) {
            LOG.debug("Cannot close a console input", e);
        }
    }

    /** When the machine runs out of memory, Linux should end a server, which is restarted, rather than the agent that looks after all of them. */
    private static void preferForOutOfMemory(long pid) {
        try {
            Files.writeString(Path.of("/proc/" + pid + "/oom_score_adj"), "300");
        } catch (IOException e) {
            LOG.debug("Cannot set the memory priority of process {}", pid, e);
        }
    }

    /**
     * Finds a process that was started by an earlier run of the agent. Empty when it has ended or the id was reused.
     *
     * @param input as in {@link Launch}; agents before version 1.1 did not create it
     */
    public static Optional<ServerProcess> adopt(long pid, Instant startedAt, Path input) {
        return ProcessHandle.of(pid).filter(ProcessHandle::isAlive)
            .filter(h -> h.info().startInstant().map(s -> Duration.between(s, startedAt).abs().toMillis() < 1000).orElse(false))
            .map(h -> {
                var pipe = readsFrom(pid, input) ? input.toAbsolutePath() : null;
                OutputStream stream = null;
                try {
                    stream = pipe == null ? null : openPipe(pipe);
                } catch (IOException e) {
                    LOG.warn("Cannot open the console input of process {}: {}", pid, e.toString());
                    pipe = null;
                }
                return new ServerProcess(h, startedAt, pipe, stream, h.onExit().thenApply(p -> new Exit(null)));
            });
    }

    private static boolean readsFrom(long pid, Path file) {
        try {
            return Files.isSameFile(Path.of("/proc/" + pid + "/fd/0"), file);
        } catch (IOException e) {
            return false;
        }
    }

    /** The named pipe from which the process reads console input, for others who want to write to it. */
    public Optional<Path> input() {
        return Optional.ofNullable(pipe);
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

    /** Writes a console line. Returns false when the input cannot be reached, which is the case after adoption if there is no named pipe. */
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
