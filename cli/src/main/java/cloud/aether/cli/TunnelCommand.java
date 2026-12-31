package cloud.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.util.List;

@Command(name = "tunnel", description = "Make the dashboard reachable through Cloudflare, without an open port")
final class TunnelCommand {
    @Command(description = "Start the tunnel. Without options it gets a random address, which changes with every start. Needs root, for example with sudo")
    public int start(@Option(names = "--hostname", paramLabel = "NAME",
                         description = "Use this name of a domain that you have at Cloudflare. Prints a link to sign in with") String hostname,
                     @Option(names = "--token", description = "Use a tunnel that you created in Cloudflare's dashboard. Asks for its token, or reads it from standard input")
                     boolean token) throws IOException, InterruptedException {
        if (hostname != null && token) {
            throw new CliException(CliException.USAGE, "Choose either --hostname or --token");
        }
        return run(token ? List.of("start", "--token") : hostname != null ? List.of("start", "--hostname", hostname) : List.of("start"));
    }

    @Command(description = "Show whether the tunnel is connected, and the address of the dashboard")
    public int status() throws IOException, InterruptedException {
        return run(List.of("status"));
    }

    @Command(description = "Stop the tunnel. Needs root, for example with sudo")
    public int stop() throws IOException, InterruptedException {
        return run(List.of("stop"));
    }

    private static int run(List<String> arguments) throws IOException, InterruptedException {
        return MachineScript.run(MachineScript.find("tunnel.sh"), arguments, """
            This works on the machine where install.sh has installed the controller.
            For a container, see https://github.com/Shvquu/aethercloud/blob/main/documentation/INSTALLATION.md#cloudflare-tunnel""");
    }
}
