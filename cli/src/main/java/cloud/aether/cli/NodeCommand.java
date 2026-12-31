package cloud.aether.cli;

import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.RootRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.List;

@Command(name = "node", description = "Manage node agents")
final class NodeCommand {
    private final Cli cli;

    NodeCommand(Cli cli) {
        this.cli = cli;
    }

    @Command(description = "List node agents")
    public void list() {
        var nodes = cli.await(cli.client().nodes().list());
        cli.out.result(nodes, () -> cli.out.table(List.of("NAME", "STATUS", "AGENT", "INSTANCES", "CPU", "CONNECTED", "HEARTBEAT"), nodes.stream().map(n ->
            Output.cells(n.name(), cli.out.state(n.status()), n.agentVersion(), n.instances(), n.usage() == null ? "-" : Output.percent(n.usage().cpuPercent()),
                n.connectedSince() == null ? "-" : Output.since(n.connectedSince()), n.lastHeartbeat() == null ? "-" : Output.since(n.lastHeartbeat()) + " ago")).toList()));
    }

    @Command(description = "Show one node agent")
    public void info(@Parameters(paramLabel = "NAME") String name) {
        var n = cli.await(cli.client().nodes().get(name));
        cli.out.result(n, () -> cli.out.details("Name", n.name(), "Id", n.id(), "Status", cli.out.state(n.status()), "Agent", n.agentVersion(),
            "Protocol", n.protocolVersion(), "Connects from", n.remoteAddress(), "Instances", n.instances(), "Connected", Output.time(n.connectedSince()),
            "Last heartbeat", Output.time(n.lastHeartbeat()), "Enrolled", Output.time(n.enrolledAt())));
    }

    @Command(description = "Check a node agent; the exit code is 0 only if it is online")
    public int status(@Parameters(paramLabel = "NAME") String name) {
        var n = cli.await(cli.client().nodes().get(name));
        cli.out.result(n, () -> cli.out.line(n.name() + "  " + cli.out.state(n.status())));
        return n.status() == NodeStatus.ONLINE ? 0 : CliException.FAILED;
    }

    @Command(description = "Register a machine and print the command that joins it; 'root register' has more options")
    public void register(@Parameters(paramLabel = "NAME") String name, @Option(names = "--region", description = "Region such as eu") String region) {
        var enrollment = cli.await(cli.client().roots().register(new RootRequest(name, null, null, null, null, region, null, null, null, null, null, null, null)));
        cli.out.result(enrollment, () -> {
            cli.out.note("Run this on the machine. It works once and expires " + Output.time(enrollment.expiresAt()) + ":");
            cli.out.line(enrollment.command());
        });
    }

    @Command(description = "Restart the agent; servers keep running")
    public void restart(@Parameters(paramLabel = "NAME") String name) {
        cli.await(cli.client().nodes().restart(name));
        cli.out.success("The agent on " + name + " restarts");
    }

    @Command(description = "Show the log of the agent")
    public void logs(@Parameters(paramLabel = "NAME") String name,
                     @Option(names = {"-n", "--lines"}, defaultValue = "100", description = "How many lines (default: ${DEFAULT-VALUE})") int lines) {
        var log = cli.await(cli.client().nodes().logs(name, lines));
        cli.out.result(log, () -> log.lines().forEach(cli.out::line));
    }
}
