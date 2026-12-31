package cloud.aether.cli;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Starts the script that updates an installation. It is part of the release that also contains this command line. */
final class Update {
    private Update() {
    }

    /** {@code update.sh} of the controller's release, where this program is {@code cli/lib/<name>.jar}. */
    static Path script() {
        try {
            var jar = Path.of(Update.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return jar.resolve("../../../update.sh").normalize();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the script in the terminal of this program and returns its exit code. */
    static int run(Path script, List<String> arguments) throws IOException, InterruptedException {
        if (!Files.isExecutable(script)) {
            throw new CliException(CliException.USAGE, """
                This works on a machine where install.sh has installed the controller, and on root servers as 'aether-node update'.
                In a container, pull the new image instead. For the command line alone, download the new release:
                https://github.com/Shvquu/aethercloud/releases/latest""");
        }
        var command = new ArrayList<String>();
        command.add(script.toString());
        command.addAll(arguments);
        return new ProcessBuilder(command).inheritIO().start().waitFor();
    }
}
