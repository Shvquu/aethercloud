package cloud.aether.node.process;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@Timeout(60)
class ConsoleScreensTest {
    /** A server that answers each line. */
    private static final List<String> SERVER = List.of("/bin/sh", "-c", "echo started; while IFS= read -r line; do echo \"got $line\"; [ \"$line\" != stop ] || exit 0; done");

    @TempDir
    Path directory;
    private ConsoleScreens screens;
    private final List<ServerProcess> servers = new ArrayList<>();

    @BeforeEach
    void requireScreen() {
        // The build on GitHub installs it.
        assumeTrue(ConsoleScreens.isInstalled(), "screen is not installed");
        screens = new ConsoleScreens(directory.resolve("s"));
    }

    @AfterEach
    void endServers() throws Exception {
        servers.forEach(ServerProcess::kill);
        await(() -> screens == null || screens.sessions().isEmpty());
    }

    private ServerProcess server(String name) throws IOException {
        var server = ServerProcess.launch(new ServerProcess.Launch(SERVER, directory, console(name).path(), directory.resolve(name + ".in"), Map.of()));
        servers.add(server);
        return server;
    }

    private ConsoleFile console(String name) {
        return new ConsoleFile(directory.resolve(name + ".log"), 1_000_000);
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!condition.call()) {
            assertThat(System.nanoTime()).as("not reached within 20 seconds").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private void screen(String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("screen"));
        command.addAll(List.of(arguments));
        var builder = new ProcessBuilder(command).inheritIO();
        builder.environment().put("SCREENDIR", directory.resolve("s").toString());
        assertThat(builder.start().waitFor()).isZero();
    }

    private boolean shows(String name, String text) throws Exception {
        var copy = directory.resolve("copy");
        Files.deleteIfExists(copy);
        screen("-S", screens.find(name).orElseThrow().id(), "-X", "hardcopy", copy.toString());
        await(() -> Files.exists(copy));
        return Files.readString(copy).contains(text);
    }

    @Test
    void showsTheConsoleAndPassesOnWhatIsTyped() throws Exception {
        var server = server("Lobby-1");
        var other = server("Lobby-10");
        screens.open("Lobby-10", other, console("Lobby-10").path());
        screens.open("Lobby-1", server, console("Lobby-1").path());
        assertThat(screens.sessions()).extracting(ConsoleScreens.Session::name).containsExactly("Lobby-1", "Lobby-10");
        await(() -> shows("Lobby-1", "started"));
        // Ctrl-C and Ctrl-D must not end anything.
        screen("-S", screens.find("lobby-1").orElseThrow().id(), "-X", "stuff", "\003\004say hello\r");
        await(() -> shows("Lobby-1", "got say hello"));
        assertThat(console("Lobby-1").tail(10)).containsExactly("started", "got say hello");
        assertThat(console("Lobby-10").tail(10)).containsExactly("started");
        // The agent and people at the console write to the same input.
        assertThat(server.writeLine("from the dashboard")).isTrue();
        await(() -> shows("Lobby-1", "got from the dashboard"));
        server.writeLine("stop");
        await(() -> screens.find("Lobby-1").isEmpty());
        assertThat(screens.find("Lobby-10")).isPresent();
    }

    @Test
    void aServerDoesNotNeedItsSession() throws Exception {
        var server = server("Lobby-1");
        var console = console("Lobby-1");
        screens.open("Lobby-1", server, console.path());
        var first = screens.find("Lobby-1").orElseThrow();
        screens.ensure("Lobby-1", server, console.path());
        assertThat(screens.sessions()).containsExactly(first);
        screen("-S", first.id(), "-X", "quit");
        await(() -> screens.sessions().isEmpty());
        assertThat(server.isAlive()).isTrue();
        screens.ensure("Lobby-1", server, console.path());
        await(() -> shows("Lobby-1", "started"));

        // The next run of the server gets a new one.
        var second = screens.find("Lobby-1").orElseThrow();
        server.kill();
        var restarted = server("Lobby-1");
        screens.open("Lobby-1", restarted, console.path());
        await(() -> screens.sessions().size() == 1);
        assertThat(screens.find("Lobby-1")).isPresent().get().isNotEqualTo(second);
        await(() -> shows("Lobby-1", "started"));
    }

    @Test
    void replacesUnknownTerminals() {
        assertThat(ConsoleScreens.terminal("xterm-unknown")).isEqualTo("xterm-256color");
        assertThat(ConsoleScreens.terminal("../../etc")).isEqualTo("xterm-256color");
        assertThat(ConsoleScreens.terminal(null)).isEqualTo("xterm-256color");
        assertThat(ConsoleScreens.terminal("xterm")).isEqualTo("xterm");
    }
}
