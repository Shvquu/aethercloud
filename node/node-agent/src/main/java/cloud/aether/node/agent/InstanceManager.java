package cloud.aether.node.agent;

import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceStats;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.minecraft.Compatibility;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.SafePaths;
import cloud.aether.common.util.Threads;
import cloud.aether.node.deployment.InstanceFiles;
import cloud.aether.node.deployment.SoftwareRepository;
import cloud.aether.node.monitoring.MachineMonitor;
import cloud.aether.node.process.ConsoleFile;
import cloud.aether.node.process.ConsoleScreens;
import cloud.aether.node.process.JavaRuntimes;
import cloud.aether.node.process.ServerProcess;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;
import cloud.aether.protocol.message.NodeMessages.StartInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Runs the instances the controller assigns to this node, from provisioning to removal. */
final class InstanceManager {
    private static final Logger LOG = LoggerFactory.getLogger(InstanceManager.class);
    private static final Pattern READY = Pattern.compile("Done \\([0-9.,]+s\\)!");
    /** Time and level, such as {@code [12:00:00 INFO]:}. Paper 26.3 also says where the answer to a command comes from. */
    private static final Pattern BEFORE_MESSAGE = Pattern.compile("(\\[[^\\]]*]:?\\s*)*(System chat: )?");
    private static final Pattern INSTANCE_ID = Pattern.compile("[a-z]{3}_[A-Za-z0-9]{1,40}");
    private static final Duration TERMINATE_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration EVACUATION_TIMEOUT = Duration.ofSeconds(10);

    /** Connection of the manager to the outside. */
    interface Output {
        void state(NodeMessages.InstanceStateChanged event);

        void console(NodeMessages.InstanceOutput output);
    }

    record Paths(Path instances, Path records, Path consoles, Path tokens, Path discarded) {
        static Paths below(Path data) {
            return new Paths(data.resolve("instances"), data.resolve("records"), data.resolve("consoles"), data.resolve("tokens"), data.resolve("discarded"));
        }
    }

    private static final class Managed {
        final ReentrantLock lock = new ReentrantLock();
        volatile StartInstance spec;
        final String token;
        final ConsoleFile console;
        volatile InstanceState state;
        volatile ServerProcess process;
        volatile boolean stopRequested;
        /** Guarded by {@code lock}: it is decided whether the directory stays, so that can no longer change. */
        boolean cleanedUp;
        volatile boolean watched;
        /** Guards {@code following} together with the position in the console. */
        final ReentrantLock reading = new ReentrantLock();
        /** Whether the console is read without gaps, for a viewer or until the server is ready. */
        boolean following;
        volatile boolean maintenance;
        volatile Map<String, String> attributes = Map.of();
        volatile LinkMessages.Status status;
        volatile Thread preparing;
        /** Why the agent ended the process itself. */
        volatile String failure;

        Managed(StartInstance spec, String token, ConsoleFile console, InstanceState state) {
            this.spec = spec;
            this.token = token;
            this.console = console;
            this.state = state;
            this.maintenance = spec.maintenance();
            // A start is read from its first line. Of a server that already runs, only what a viewer asks for.
            this.following = state != InstanceState.RUNNING;
        }
    }

    private final NodeConfig config;
    private final String nodeName;
    private final Paths paths;
    private final JavaRuntimes java;
    private final SoftwareRepository software;
    private final InstanceFiles preparation;
    private final MachineMonitor monitor;
    private final Output output;
    private final ConsoleScreens screens;
    private final Map<String, Managed> instances = new ConcurrentHashMap<>();
    /** Held while the files of an instance are prepared, copied, replaced or removed. */
    private final Map<String, ReentrantLock> files = new ConcurrentHashMap<>();
    private final ExecutorService workers = Threads.virtual("aether-instance");
    private volatile LinkServer link;
    /** Ends work on the files of an instance that is about to be removed. */
    private volatile Consumer<String> beforeRemoval = id -> { };
    private volatile boolean closing;

    InstanceManager(NodeConfig config, String nodeName, JavaRuntimes java, SoftwareRepository software, InstanceFiles preparation, MachineMonitor monitor, Output output) {
        this.config = config;
        this.nodeName = nodeName;
        this.paths = Paths.below(config.data());
        this.java = java;
        this.software = software;
        this.preparation = preparation;
        this.monitor = monitor;
        this.output = output;
        this.screens = new ConsoleScreens(config.screens());
    }

    void useLink(LinkServer server) {
        link = server;
    }

    void beforeRemoval(Consumer<String> action) {
        beforeRemoval = action;
    }

    /** The lock on the files of an instance. Who holds it for longer has to end when the instance is removed, see {@link #beforeRemoval}. */
    ReentrantLock files(String instanceId) {
        return files.computeIfAbsent(instanceId, id -> new ReentrantLock());
    }

    /** Takes over the processes that kept running while the agent was down. */
    void adopt() throws IOException {
        screens.clean();
        for (var saved : InstanceRecord.loadAll(paths.records())) {
            var id = saved.spec().instanceId();
            var process = saved.pid() == 0 ? null : ServerProcess.adopt(saved.pid(), saved.processStartedAt(), input(id)).orElse(null);
            if (process == null) {
                LOG.info("{} ended while the agent was not running", saved.spec().name());
                Files.deleteIfExists(InstanceRecord.file(paths.records(), id));
                continue;
            }
            var managed = new Managed(saved.spec(), saved.token(), console(id), saved.state() == InstanceState.STOPPING ? InstanceState.STOPPING : saved.state());
            managed.process = process;
            managed.stopRequested = saved.state() == InstanceState.STOPPING;
            managed.console.skipToEnd();
            instances.put(id, managed);
            LOG.info("Adopted {} (process {})", saved.spec().name(), process.pid());
            process.onExit().thenAcceptAsync(exit -> ended(managed, exit), workers);
            if (managed.state == InstanceState.STARTING) {
                // Readiness may have been announced in the meantime.
                if (managed.console.tail(500).stream().anyMatch(l -> READY.matcher(l).find())) {
                    transition(managed, InstanceState.RUNNING);
                }
            }
            workers.execute(() -> follow(managed, Duration.ofSeconds(managed.spec.startupTimeoutSeconds())));
            if (managed.stopRequested) {
                workers.execute(() -> shutDown(managed));
            }
        }
    }

    private ConsoleFile console(String id) {
        return new ConsoleFile(paths.consoles().resolve(id + ".log"), config.consoleMaxMb() * 1024L * 1024);
    }

    /** What is written to this named pipe is typed into the console. */
    private Path input(String id) {
        return paths.consoles().resolve(id + ".in");
    }

    /** Ids become names of files. */
    static void requireId(String id) {
        if (id == null || !INSTANCE_ID.matcher(id).matches()) {
            throw AetherException.invalid("Invalid instance id");
        }
    }

    Path directory(String id) {
        requireId(id);
        return paths.instances().resolve(id);
    }

    private Managed require(String id) {
        var managed = instances.get(id);
        if (managed == null) {
            throw AetherException.notFound("Instance", id);
        }
        return managed;
    }

    // ---- start ---------------------------------------------------------------------------------------------------

    void start(StartInstance spec) {
        directory(spec.instanceId());
        var managed = new Managed(spec, Hashing.randomSecret(32), console(spec.instanceId()), InstanceState.PREPARING);
        var accepted = instances.compute(spec.instanceId(), (id, current) -> {
            if (closing) {
                // The controller replaces the servers that stop now. It has to wait until this agent is back, or gone for good.
                throw new AetherException(ErrorCode.NODE_UNAVAILABLE, "The node is shutting down");
            }
            if (current != null && current.state.isActive()) {
                if (current.state == InstanceState.STOPPING) {
                    throw AetherException.conflict(spec.name() + " is still stopping");
                }
                return current; // A repeated request.
            }
            if (current != null) {
                managed.watched = current.watched;
            }
            return managed;
        });
        if (accepted == managed) {
            transition(managed, InstanceState.PREPARING);
            workers.execute(() -> run(managed));
        }
    }

    private void run(Managed managed) {
        var spec = managed.spec;
        managed.preparing = Thread.currentThread();
        try {
            var directory = directory(spec.instanceId());
            Path jar;
            int javaVersion;
            List<String> jarArguments;
            if (spec.software() == SoftwareType.CUSTOM) {
                prepare(spec, nodeName, directory);
                jar = directory.resolve("server.jar");
                javaVersion = Compatibility.requiredJava(spec.software(), spec.version());
                jarArguments = List.of();
                if (!Files.isRegularFile(jar)) {
                    throw AetherException.conflict("CUSTOM software needs a template that contains server.jar");
                }
            } else {
                var resolved = software.resolve(spec.software(), spec.version(), spec.build());
                prepare(spec, nodeName, directory);
                jar = resolved.jar();
                javaVersion = resolved.javaVersion();
                jarArguments = resolved.jvmArguments();
            }
            requireFreePort(spec);
            Files.createDirectories(paths.tokens());
            var tokenFile = paths.tokens().resolve(spec.instanceId());
            Files.deleteIfExists(tokenFile);
            SecretBox.writePrivate(tokenFile, managed.token);
            launch(managed, command(spec, java.executable(javaVersion), jarArguments, jar.toAbsolutePath()), directory, tokenFile);
        } catch (IOException | RuntimeException e) {
            Thread.interrupted();
            managed.preparing = null;
            if (managed.stopRequested) {
                finish(managed, InstanceState.STOPPED, null, null);
            } else {
                if (!(e instanceof AetherException)) {
                    LOG.error("{} cannot start", spec.name(), e);
                }
                finish(managed, InstanceState.CRASHED, null, "Start failed: " + AetherException.describe(e));
            }
        }
    }

    /** Waits while the files are copied or replaced: a backup of a stopped server has to be one state of it. */
    private void prepare(StartInstance spec, String node, Path directory) {
        var lock = files(spec.instanceId());
        try {
            lock.lockInterruptibly();
        } catch (InterruptedException e) {
            throw AetherException.conflict("stopped");
        }
        try {
            preparation.prepare(spec, node, directory);
        } finally {
            lock.unlock();
        }
    }

    private static List<String> command(StartInstance spec, Path executable, List<String> jarArguments, Path jar) {
        var command = new ArrayList<String>();
        command.add(executable.toString());
        command.add("-Xms" + spec.memoryMinMb() + "M");
        command.add("-Xmx" + spec.memoryMaxMb() + "M");
        command.add("-XX:ActiveProcessorCount=" + Math.max(1, (int) Math.ceil(spec.cpuLimit())));
        // A server without memory hangs; ending it lets the recovery take over.
        command.add("-XX:+ExitOnOutOfMemoryError");
        command.addAll(ServerProcess.UTF8_ARGUMENTS);
        command.add("-Dterminal.jline=false");
        command.add("-Dterminal.ansi=false");
        command.addAll(jarArguments);
        command.addAll(spec.jvmArgs());
        command.add("-jar");
        command.add(jar.toString());
        if (spec.software() == SoftwareType.PAPER || spec.software() == SoftwareType.PURPUR) {
            command.add("--nogui");
        }
        return command;
    }

    private static void requireFreePort(StartInstance spec) {
        try (var probe = new ServerSocket()) {
            probe.setReuseAddress(true);
            probe.bind(new InetSocketAddress(spec.bindAddress(), spec.port()));
        } catch (IOException e) {
            throw AetherException.conflict("Port " + spec.port() + " is used by another program");
        }
    }

    private void launch(Managed managed, List<String> command, Path directory, Path tokenFile) throws IOException {
        var spec = managed.spec;
        var environment = Map.of(LinkMessages.ENV_ADDRESS, link.address(), LinkMessages.ENV_TOKEN_FILE, tokenFile.toString(),
            LinkMessages.ENV_INSTANCE, spec.instanceId(), LinkMessages.ENV_NAME, spec.name(), LinkMessages.ENV_GROUP, spec.group(),
            LinkMessages.ENV_NODE, nodeName);
        managed.lock.lock();
        try {
            managed.preparing = null;
            if (managed.stopRequested) {
                throw AetherException.conflict("stopped");
            }
            managed.process = ServerProcess.launch(new ServerProcess.Launch(command, directory, managed.console.path(), input(spec.instanceId()), environment));
            LOG.info("Started {} on port {} (process {})", spec.name(), spec.port(), managed.process.pid());
            transition(managed, InstanceState.STARTING);
        } finally {
            managed.lock.unlock();
        }
        managed.process.onExit().thenAcceptAsync(exit -> ended(managed, exit), workers);
        screens.open(spec.name(), managed.process, managed.console.path());
        follow(managed, Duration.ofSeconds(spec.startupTimeoutSeconds()));
    }

    /** Watches the console for readiness and viewers, and enforces the startup timeout. */
    private void follow(Managed managed, Duration startupTimeout) {
        long deadline = System.nanoTime() + startupTimeout.toNanos();
        for (int round = 0; managed.process.isAlive(); round++) {
            boolean starting = managed.state == InstanceState.STARTING;
            var lines = output(managed, starting);
            if (starting) {
                if (lines.stream().anyMatch(l -> READY.matcher(l).find()) || managed.spec.software() == SoftwareType.CUSTOM && answers(managed.spec.port())) {
                    ready(managed.spec.instanceId());
                } else if (System.nanoTime() > deadline) {
                    LOG.warn("{} did not become ready within {}s", managed.spec.name(), startupTimeout.toSeconds());
                    managed.failure = "The server was not ready within " + startupTimeout.toSeconds() + " seconds";
                    managed.process.kill();
                    return;
                }
            }
            if (round % 240 == 239) {
                managed.console.rotateIfNeeded();
                // Someone may have ended it, or installed screen just now.
                screens.ensure(managed.spec.name(), managed.process, managed.console.path());
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Reads what is new for viewers and for a start that is still going on. */
    private List<String> output(Managed managed, boolean starting) {
        managed.reading.lock();
        try {
            if (!starting && !managed.watched) {
                managed.following = false;
                return List.of();
            }
            managed.following = true;
            var lines = managed.console.readNew();
            if (managed.watched) {
                emit(managed, lines);
            }
            return lines;
        } finally {
            managed.reading.unlock();
        }
    }

    private void emit(Managed managed, List<String> lines) {
        for (int i = 0; i < lines.size(); i += 200) {
            output.console(new NodeMessages.InstanceOutput(managed.spec.instanceId(), List.copyOf(lines.subList(i, Math.min(lines.size(), i + 200)))));
        }
    }

    private static boolean answers(int port) {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 200);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** The server accepts players, as announced by its plugin or console. */
    void ready(String instanceId) {
        var managed = instances.get(instanceId);
        if (managed != null) {
            managed.lock.lock();
            try {
                if (managed.state == InstanceState.STARTING) {
                    transition(managed, InstanceState.RUNNING);
                }
            } finally {
                managed.lock.unlock();
            }
        }
    }

    private void ended(Managed managed, ServerProcess.Exit exit) {
        monitor.forget(managed.process.pid());
        if (managed.watched) {
            emit(managed, managed.console.readNew());
        }
        link.drop(managed.spec.instanceId());
        if (managed.stopRequested) {
            finish(managed, InstanceState.STOPPED, exit.exitCode(), null);
        } else {
            var code = exit.exitCode() == null ? "" : " with exit code " + exit.exitCode();
            finish(managed, InstanceState.CRASHED, exit.exitCode(), managed.failure != null ? managed.failure : managed.state == InstanceState.STARTING
                ? "The process ended before it was ready" + code : "The process ended unexpectedly" + code);
        }
    }

    /** Cleans up before the end is announced, because the controller may answer with a new start at once. */
    private void finish(Managed managed, InstanceState state, Integer exitCode, String message) {
        boolean keep;
        managed.lock.lock();
        try {
            managed.cleanedUp = true;
            keep = managed.spec.persistent();
        } finally {
            managed.lock.unlock();
        }
        try {
            Files.deleteIfExists(InstanceRecord.file(paths.records(), managed.spec.instanceId()));
            Files.deleteIfExists(paths.tokens().resolve(managed.spec.instanceId()));
            Files.deleteIfExists(input(managed.spec.instanceId()));
            if (!keep) {
                SafePaths.deleteTree(directory(managed.spec.instanceId()));
            }
        } catch (IOException e) {
            LOG.warn("Cannot clean up after {}: {}", managed.spec.name(), e.toString());
        }
        managed.lock.lock();
        try {
            managed.state = state;
            instances.remove(managed.spec.instanceId(), managed);
            announce(managed, exitCode, message);
        } finally {
            managed.lock.unlock();
        }
    }

    private void transition(Managed managed, InstanceState state) {
        managed.lock.lock();
        try {
            managed.state = state;
            try {
                save(managed);
            } catch (IOException e) {
                LOG.error("Cannot save the record of {}; it could not be adopted after an agent restart", managed.spec.name(), e);
            }
            announce(managed, null, null);
        } finally {
            managed.lock.unlock();
        }
    }

    private void save(Managed managed) throws IOException {
        var process = managed.process;
        new InstanceRecord(managed.spec, managed.token, managed.state, process == null ? 0 : process.pid(), process == null ? null : process.startedAt())
            .save(paths.records());
    }

    private void announce(Managed managed, Integer exitCode, String message) {
        LOG.info("{} is {}{}", managed.spec.name(), managed.state, message == null ? "" : ": " + message);
        output.state(new NodeMessages.InstanceStateChanged(managed.spec.instanceId(), managed.state, exitCode, message,
            managed.state == InstanceState.CRASHED && managed.process != null ? managed.console.tail(60) : null, Instant.now()));
    }

    // ---- stop ----------------------------------------------------------------------------------------------------

    void stop(String instanceId, boolean force, String reason) {
        var managed = instances.get(instanceId);
        if (managed == null) {
            // The controller has missed something; tell it again.
            output.state(new NodeMessages.InstanceStateChanged(instanceId, InstanceState.STOPPED, null, null, null, Instant.now()));
            return;
        }
        boolean first;
        managed.lock.lock();
        try {
            first = !managed.stopRequested;
            managed.stopRequested = true;
            if (managed.process == null) {
                var preparing = managed.preparing;
                if (preparing != null) {
                    preparing.interrupt();
                }
                return;
            }
            if (first) {
                transition(managed, InstanceState.STOPPING);
            }
        } finally {
            managed.lock.unlock();
        }
        if (force) {
            managed.process.kill();
        } else if (first) {
            LOG.info("Stopping {}: {}", managed.spec.name(), reason);
            workers.execute(() -> {
                evacuate(managed, reason == null ? "" : reason);
                shutDown(managed);
            });
        }
    }

    /** Gives the plugin the chance to warn players and to move them to other servers or proxies. */
    private void evacuate(Managed managed, String reason) {
        if (!link.isLinked(managed.spec.instanceId())) {
            return;
        }
        try {
            CompletableFuture.anyOf(managed.process.onExit(),
                    link.request(managed.spec.instanceId(), new LinkMessages.StopNotice(reason, managed.spec.stopTimeoutSeconds()), Void.class))
                .get(EVACUATION_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | java.util.concurrent.ExecutionException e) {
            LOG.debug("{} did not finish its preparations to stop: {}", managed.spec.name(), AetherException.describe(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Asks politely first: console command, then termination signal, then kill. */
    private void shutDown(Managed managed) {
        var command = managed.spec.software().isProxy() ? "shutdown" : "stop";
        boolean asked = managed.process.writeLine(command) || link.send(managed.spec.instanceId(), new LinkMessages.Command(command));
        if (asked && exited(managed, Duration.ofSeconds(managed.spec.stopTimeoutSeconds()))) {
            return;
        }
        managed.process.terminate();
        if (!exited(managed, asked ? TERMINATE_TIMEOUT : Duration.ofSeconds(managed.spec.stopTimeoutSeconds()))) {
            LOG.warn("{} did not stop in time and is killed", managed.spec.name());
            managed.process.kill();
        }
    }

    private static boolean exited(Managed managed, Duration timeout) {
        try {
            managed.process.onExit().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException e) {
            return !managed.process.isAlive();
        }
    }

    /** Stops the instance if needed and removes everything that belongs to it. Returns when it is gone. */
    void delete(String instanceId) {
        stopAndWait(instanceId);
        beforeRemoval.accept(instanceId);
        var lock = files(instanceId);
        lock.lock();
        try {
            SafePaths.deleteTree(directory(instanceId));
            for (var suffix : List.of(".log", ".log.1")) {
                Files.deleteIfExists(paths.consoles().resolve(instanceId + suffix));
            }
            Files.deleteIfExists(InstanceRecord.file(paths.records(), instanceId));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Ends an instance that the controller does not know. Its data may be the only copy, for example of a world that is newer
     * than the backup the controller was restored from, so files of persistent instances are kept in {@code discarded}.
     */
    void discard(String instanceId) {
        var managed = instances.get(instanceId);
        if (managed != null && managed.spec.persistent()) {
            stopAndWait(instanceId);
            var target = moveToDiscarded(instanceId, managed.spec.name());
            LOG.warn("The controller does not know {}. It was stopped, and its files are kept in {}", managed.spec.name(), target);
        }
        delete(instanceId);
    }

    /** The instance has become persistent while it runs. When this returns, its directory stays, also if the agent restarts before it ends. */
    void keepFiles(String instanceId) {
        var managed = require(instanceId);
        managed.lock.lock();
        try {
            if (managed.cleanedUp) {
                throw AetherException.conflict(managed.spec.name() + " has just ended");
            }
            if (!managed.spec.persistent()) {
                var before = managed.spec;
                managed.spec = before.keepingFiles();
                try {
                    save(managed);
                } catch (IOException e) {
                    managed.spec = before;
                    throw e;
                }
                LOG.info("{} keeps its files from now on", managed.spec.name());
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } finally {
            managed.lock.unlock();
        }
    }

    /** The instance is no longer persistent. Its files may be the only copy of a world, so they are moved away instead of being deleted. */
    void setFilesAside(String instanceId, String name) {
        if (instances.containsKey(instanceId)) {
            throw AetherException.conflict(name + " has not ended yet");
        }
        if (Files.isDirectory(directory(instanceId))) {
            LOG.warn("{} is no longer persistent and starts with fresh files. The previous ones are kept in {}", name, moveToDiscarded(instanceId, name));
        }
    }

    private Path moveToDiscarded(String instanceId, String name) {
        beforeRemoval.accept(instanceId);
        var lock = files(instanceId);
        lock.lock();
        try {
            Files.createDirectories(paths.discarded());
            var target = SafePaths.resolve(paths.discarded(), name + "-" + instanceId);
            if (Files.exists(target)) {
                target = target.resolveSibling(target.getFileName() + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
            }
            Files.move(directory(instanceId), target);
            return target;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } finally {
            lock.unlock();
        }
    }

    private void stopAndWait(String instanceId) {
        var managed = instances.get(instanceId);
        if (managed != null) {
            stop(instanceId, false, "removed");
            long deadline = System.nanoTime() + Duration.ofSeconds(managed.spec.stopTimeoutSeconds() + 30L).toNanos();
            while (instances.get(instanceId) == managed) {
                if (System.nanoTime() > deadline) {
                    throw AetherException.conflict(managed.spec.name() + " does not stop");
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw AetherException.conflict("interrupted");
                }
            }
        }
    }

    void stopAll(Duration timeout) {
        closing = true;
        instances.keySet().forEach(id -> stop(id, false, "the node is shutting down"));
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!instances.isEmpty() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // ---- backups -------------------------------------------------------------------------------------------------

    /**
     * The process whose files are about to be copied, or null if the instance does not run. While it starts or stops, its files change
     * in ways that nobody can pause.
     */
    ServerProcess processForBackup(String instanceId) {
        var managed = instances.get(instanceId);
        if (managed == null) {
            return null;
        }
        if (managed.state != InstanceState.RUNNING) {
            throw AetherException.conflict(managed.spec.name() + " is " + managed.state.name().toLowerCase(Locale.ROOT) + "; try again when it runs or has stopped");
        }
        return managed.process;
    }

    /** Whether the instance is as it was when {@link #processForBackup} returned {@code process}. */
    boolean isUnchanged(String instanceId, ServerProcess process) {
        var managed = instances.get(instanceId);
        return managed == null ? process == null : managed.process == process && (process == null || managed.state == InstanceState.RUNNING && process.isAlive());
    }

    boolean isActive(String instanceId) {
        return instances.containsKey(instanceId);
    }

    /** Whether the instance has a process that takes commands. */
    boolean isRunning(String instanceId) {
        var managed = instances.get(instanceId);
        return managed != null && managed.process != null && managed.process.isAlive();
    }

    boolean isProxy(String instanceId) {
        return require(instanceId).spec.software().isProxy();
    }

    /** Proxies and servers with software of their own have no commands that AETHER knows. */
    boolean hasWorlds(String instanceId) {
        var software = require(instanceId).spec.software();
        return software == SoftwareType.PAPER || software == SoftwareType.PURPUR;
    }

    /**
     * Sends a command and waits until the server itself writes one of the answers. Returns the answer, or null if none comes in time.
     * What players write does not count: their names stand before it, not only the time and other values in brackets.
     */
    String ask(String instanceId, String command, Duration timeout, List<String> answers) {
        var managed = require(instanceId);
        long position = managed.console.end();
        command(instanceId, command);
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline && managed.process.isAlive()) {
            for (var line : managed.console.since(position)) {
                for (var answer : answers) {
                    int at = line.indexOf(answer);
                    if (at >= 0 && BEFORE_MESSAGE.matcher(line.substring(0, at)).matches()) {
                        return answer;
                    }
                }
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw AetherException.conflict("interrupted");
            }
        }
        return null;
    }

    // ---- interaction ---------------------------------------------------------------------------------------------

    void command(String instanceId, String command) {
        var managed = require(instanceId);
        if (command.chars().anyMatch(c -> c < 0x20)) {
            throw AetherException.invalid("A command is a single line");
        }
        if (managed.process == null || !managed.process.writeLine(command) && !link.send(instanceId, new LinkMessages.Command(command))) {
            throw AetherException.conflict("The console of " + managed.spec.name() + " cannot be reached, and its AETHER plugin is not connected");
        }
    }

    List<String> logs(String instanceId, int lines) {
        directory(instanceId);
        return console(instanceId).tail(lines);
    }

    void watch(String instanceId, boolean enabled) {
        var managed = instances.get(instanceId);
        if (managed != null) {
            managed.reading.lock();
            try {
                // Everything from this moment on belongs to the viewer; the log has what was before.
                if (enabled && !managed.following) {
                    managed.console.skipToEnd();
                    managed.following = true;
                }
                managed.watched = enabled;
            } finally {
                managed.reading.unlock();
            }
        }
    }

    void metadata(NodeMessages.InstanceMetadata metadata) {
        var managed = require(metadata.instanceId());
        managed.maintenance = metadata.maintenance();
        managed.attributes = metadata.attributes() == null ? Map.of() : metadata.attributes();
        link.send(metadata.instanceId(), info(metadata.instanceId()));
    }

    void status(String instanceId, LinkMessages.Status status) {
        var managed = instances.get(instanceId);
        if (managed != null) {
            managed.status = status;
        }
    }

    String token(String instanceId) {
        var managed = instances.get(instanceId);
        return managed == null ? null : managed.token;
    }

    LinkMessages.InstanceInfo info(String instanceId) {
        var managed = require(instanceId);
        // The variables of the group as of the start, then what has changed since.
        var attributes = new HashMap<>(managed.spec.variables() == null ? Map.<String, String>of() : managed.spec.variables());
        attributes.putAll(managed.attributes);
        if ("true".equalsIgnoreCase(managed.spec.properties().get("online-mode"))) {
            attributes.put("aether.standalone", "true");
        }
        return new LinkMessages.InstanceInfo(instanceId, managed.spec.name(), managed.spec.group(), nodeName, managed.maintenance, attributes);
    }

    /** Working directory of an instance, also of a stopped persistent one. */
    Path workingDirectory(String instanceId) {
        var directory = directory(instanceId);
        if (!Files.isDirectory(directory)) {
            throw AetherException.notFound("Directory of instance", instanceId);
        }
        return directory;
    }

    /** Instances of a group or with an id or name, for messages between plugins. */
    List<String> matching(String group, String instance) {
        return instances.values().stream().filter(m -> group == null || m.spec.group().equalsIgnoreCase(group))
            .filter(m -> instance == null || m.spec.instanceId().equals(instance) || m.spec.name().equalsIgnoreCase(instance))
            .map(m -> m.spec.instanceId()).toList();
    }

    List<NodeMessages.InstanceReport> reports() {
        return instances.values().stream().filter(m -> m.state.isActive()).map(m -> new NodeMessages.InstanceReport(m.spec.instanceId(), m.state, m.spec.port(),
            m.process == null ? null : m.process.startedAt())).toList();
    }

    /** Repeats states that have changed since the reports in {@code sent} were made. */
    void repeatChanges(List<NodeMessages.InstanceReport> sent) {
        var known = new HashMap<String, InstanceState>();
        sent.forEach(r -> known.put(r.instanceId(), r.state()));
        for (var managed : instances.values()) {
            managed.lock.lock();
            try {
                if (managed.state.isActive() && known.get(managed.spec.instanceId()) != managed.state) {
                    output.state(new NodeMessages.InstanceStateChanged(managed.spec.instanceId(), managed.state, null, null, null, Instant.now()));
                }
            } finally {
                managed.lock.unlock();
            }
        }
    }

    List<InstanceStats> stats() {
        var result = new ArrayList<InstanceStats>();
        for (var managed : instances.values()) {
            var process = managed.process;
            var usage = process == null ? null : monitor.process(process.pid()).orElse(null);
            if (usage != null) {
                var status = managed.status == null ? new LinkMessages.Status(0, managed.spec.maxPlayers(), null, null, 0, 0) : managed.status;
                result.add(new InstanceStats(managed.spec.instanceId(), usage.cpuPercent(), usage.memoryMb(), status.heapUsedMb(), status.heapMaxMb(),
                    status.players(), status.maxPlayers(), status.tps(), status.mspt(), usage.uptimeSeconds()));
            }
        }
        return result;
    }

    List<NodeMessages.ManagedProcess> processes() {
        return instances.values().stream().map(m -> new NodeMessages.ManagedProcess(m.spec.instanceId(), m.spec.name(), m.process == null ? 0 : m.process.pid(),
            m.state, link.isLinked(m.spec.instanceId()), m.process == null ? null : m.process.startedAt())).toList();
    }

    /** Stops managing. The processes keep running and are adopted by the next agent. */
    void close() {
        workers.shutdownNow();
    }
}
