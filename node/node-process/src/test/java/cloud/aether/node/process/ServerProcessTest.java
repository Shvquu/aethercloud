package cloud.aether.node.process;

import cloud.aether.common.AetherException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class ServerProcessTest {
    /** A console program in the style of a Minecraft server. */
    private static final String SOURCE = """
        import java.io.*;
        public class Echo {
            public static void main(String[] args) throws Exception {
                System.out.println("env " + System.getenv("AETHER_TEST") + " " + System.getenv("GRADLE_USER_HOME"));
                Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("saved")));
                var in = new BufferedReader(new InputStreamReader(System.in));
                for (String line; (line = in.readLine()) != null; ) {
                    if (line.equals("stop")) System.exit(3);
                    System.out.println("\\u001B[32mgot " + line + "\\u001B[0m");
                }
                Thread.sleep(60_000);
            }
        }
        """;

    @TempDir
    Path directory;

    private ServerProcess launch(ConsoleFile console) throws Exception {
        return launch(console, directory.resolve("console.in"));
    }

    private ServerProcess launch(ConsoleFile console, Path input) throws Exception {
        var source = Files.writeString(directory.resolve("Echo.java"), SOURCE);
        var command = new java.util.ArrayList<>(List.of(JavaRuntimes.discover(List.of()).executable(21).toString()));
        command.addAll(ServerProcess.UTF8_ARGUMENTS);
        command.add(source.toString());
        return ServerProcess.launch(new ServerProcess.Launch(command, directory, console.path(), input, Map.of("AETHER_TEST", "yes")));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 1000 && !condition.getAsBoolean(); i++) {
            Thread.sleep(20);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    @Test
    void talksToTheConsoleAndReportsTheExitCode() throws Exception {
        var console = new ConsoleFile(directory.resolve("console.log"), 1_000_000);
        var process = launch(console);
        await(() -> !console.tail(10).isEmpty());
        assertThat(console.tail(10)).containsExactly("env yes null");
        console.skipToEnd();
        assertThat(process.writeLine("hello wörld")).isTrue();
        await(() -> console.tail(10).size() == 2);
        assertThat(console.readNew()).containsExactly("got hello wörld");
        assertThat(console.readNew()).isEmpty();
        process.writeLine("stop");
        assertThat(process.onExit().get(10, TimeUnit.SECONDS).exitCode()).isEqualTo(3);
        assertThat(console.tail(1)).containsExactly("saved");
        assertThat(process.writeLine("late")).isFalse();
    }

    @Test
    void adoptsRunningProcesses() throws Exception {
        var console = new ConsoleFile(directory.resolve("console.log"), 1_000_000);
        var process = launch(console);
        await(() -> !console.tail(1).isEmpty());
        var input = directory.resolve("console.in");
        assertThat(ServerProcess.adopt(process.pid(), process.startedAt().minusSeconds(60), input)).as("a reused id").isEmpty();
        var adopted = ServerProcess.adopt(process.pid(), Instant.ofEpochMilli(process.startedAt().toEpochMilli()), input).orElseThrow();
        assertThat(adopted.writeLine("still here")).isTrue();
        await(() -> console.tail(1).equals(List.of("got still here")));
        adopted.terminate();
        assertThat(adopted.onExit().get(10, TimeUnit.SECONDS).exitCode()).isNull();
        assertThat(console.tail(1)).as("shutdown hooks ran").containsExactly("saved");
        assertThat(ServerProcess.adopt(process.pid(), process.startedAt(), input)).isEmpty();
        assertThat(adopted.writeLine("late")).isFalse();
    }

    @Test
    void adoptsProcessesOfAgentsWithoutNamedPipes() throws Exception {
        var console = new ConsoleFile(directory.resolve("console.log"), 1_000_000);
        var process = launch(console, null);
        await(() -> !console.tail(1).isEmpty());
        assertThat(process.writeLine("x")).isTrue();
        assertThat(process.input()).isEmpty();
        // Left behind by another start: nobody reads it.
        var input = directory.resolve("console.in");
        assertThat(new ProcessBuilder("mkfifo", input.toString()).start().waitFor()).isZero();
        var adopted = ServerProcess.adopt(process.pid(), process.startedAt(), input).orElseThrow();
        assertThat(adopted.input()).isEmpty();
        assertThat(adopted.writeLine("x")).isFalse();
        adopted.kill();
    }

    @Test
    void killEndsUnresponsiveProcesses() throws Exception {
        var process = launch(new ConsoleFile(directory.resolve("console.log"), 1_000_000));
        process.kill();
        assertThat(process.onExit().get(10, TimeUnit.SECONDS).exitCode()).isNotZero();
    }

    @Test
    void rotatesLargeConsoles() throws Exception {
        var file = directory.resolve("console.log");
        Files.writeString(file, "line\n".repeat(100));
        var console = new ConsoleFile(file, 200);
        console.rotateIfNeeded();
        assertThat(file).isEmptyFile();
        assertThat(directory.resolve("console.log.1")).exists();
        Files.writeString(file, "after\n");
        assertThat(console.readNew()).containsExactly("after");
    }

    @Test
    void explainsMissingRuntimes() {
        assertThatThrownBy(() -> JavaRuntimes.discover(List.of()).executable(99)).isInstanceOf(AetherException.class).hasMessageContaining("Java 99");
    }
}
