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

/** What the script itself does is tested on real machines by {@code tests/install/run.sh}. */
class UpdateTest {
    @TempDir
    private Path directory;

    @Test
    void passesOnArgumentsAndExitCode() throws Exception {
        var script = directory.resolve("update.sh");
        Files.writeString(script, "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$0.arguments\"\nexit 7\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));

        assertThat(Update.run(script, List.of("--to", "1.2.3"))).isEqualTo(7);
        assertThat(directory.resolve("update.sh.arguments")).hasContent("--to\n1.2.3");
    }

    @Test
    void explainsWhatToDoWithoutAnInstallation() {
        var errors = new StringWriter();
        int code = Main.run(Map.of(), new StringReader(""), new PrintWriter(new StringWriter()), new PrintWriter(errors, true), "update");

        assertThat(code).isEqualTo(CliException.USAGE);
        assertThat(errors.toString()).contains("aether-node update", "pull the new image", "releases/latest");
    }
}
