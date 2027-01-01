package cloud.aether.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** What the scripts themselves do is tested on real machines by {@code tests/install}. */
class MachineScriptTest {
    @TempDir
    private Path directory;

    @Test
    void passesOnArgumentsAndExitCode() throws Exception {
        var script = directory.resolve("script.sh");
        Files.writeString(script, "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$0.arguments\"\nexit 7\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));

        assertThat(MachineScript.run(script, List.of("--to", "1.2.3"), "")).isEqualTo(7);
        assertThat(directory.resolve("script.sh.arguments")).hasContent("--to\n1.2.3");
    }

    @Test
    void explainsWhatToDoWithoutAnInstallation() {
        assertThat(errorOf("update")).contains("aether-node update", "pull the new image", "releases/latest");
        assertThat(errorOf("tunnel", "status")).contains("installed the controller", "#cloudflare-tunnel");
    }

    @Test
    void aTunnelHasOneSource() {
        assertThat(errorOf("tunnel", "start", "--token", "--hostname", "cloud.example.com")).contains("either");
    }

    private static String errorOf(String... arguments) {
        var errors = new StringWriter();
        int code = Main.run(Map.of(), new StringReader(""), new PrintWriter(new StringWriter()), new PrintWriter(errors, true), arguments);
        assertThat(code).isEqualTo(CliException.USAGE);
        return errors.toString();
    }
}
