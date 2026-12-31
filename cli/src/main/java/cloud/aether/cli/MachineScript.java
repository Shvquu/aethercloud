package cloud.aether.cli;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Starts scripts that change the machine of the controller. They are part of the release that also contains this command line. */
final class MachineScript {
    private MachineScript() {
    }

    /** A script of the controller's release, where this program is {@code cli/lib/<name>.jar}. */
    static Path find(String name) {
        try {
            var jar = Path.of(MachineScript.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return jar.resolve("../../..").resolve(name).normalize();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the script in the terminal of this program and returns its exit code.
     *
     * @param elsewhere what to do on a machine where the script is missing
     */
    static int run(Path script, List<String> arguments, String elsewhere) throws IOException, InterruptedException {
        if (!Files.isExecutable(script)) {
            throw new CliException(CliException.USAGE, elsewhere);
        }
        var command = new ArrayList<String>();
        command.add(script.toString());
        command.addAll(arguments);
        return new ProcessBuilder(command).inheritIO().start().waitFor();
    }
}
