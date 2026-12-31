package cloud.aether.cli;

import cloud.aether.api.model.Enrollment;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootRequest;
import cloud.aether.api.model.RootView;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.List;

@Command(name = "root", description = "Manage root servers")
final class RootCommand {
    private final Cli cli;

    RootCommand(Cli cli) {
        this.cli = cli;
    }

    @Command(description = "List root servers")
    public void list() {
        var roots = cli.await(cli.client().roots().list());
        cli.out.result(roots, () -> cli.out.table(List.of("NAME", "STATUS", "STATE", "REGION", "SERVERS", "PROXIES", "CPU", "MEMORY", "ALLOCATED"), roots.stream().map(r ->
            Output.cells(r.name(), cli.out.state(r.status()), cli.out.state(r.state()), r.region(), r.allocation().servers(), r.allocation().proxies(),
                r.usage() == null ? "-" : Output.percent(r.usage().cpuPercent()),
                r.usage() == null ? "-" : Output.memory(r.usage().memoryUsedMb()) + " / " + Output.memory(r.usage().memoryTotalMb()),
                Output.memory(r.allocation().allocatedMemoryMb()) + " / " + Output.memory(r.allocation().allocatableMemoryMb()))).toList()));
    }

    @Command(description = "Show one root server")
    public void info(@Parameters(paramLabel = "NAME") String name) {
        var r = cli.await(cli.client().roots().get(name));
        var h = r.hardware();
        var u = r.usage();
        cli.out.result(r, () -> cli.out.details("Name", r.name(), "Id", r.id(), "Description", r.description(), "Status", cli.out.state(r.status()),
            "State", cli.out.state(r.state()), "Host", r.hostname(), "Public address", r.publicAddress(), "Private address", r.privateAddress(), "Network", r.network(),
            "Region", r.region(), "Groups", Output.join(r.groups()), "Tags", Output.join(r.tags()),
            "Hardware", h == null ? null : h.cpuCores() + " cores (" + h.cpuModel() + "), " + Output.memory(h.memoryMb()) + ", " + h.os(),
            "CPU", u == null ? null : Output.percent(u.cpuPercent()) + ", load " + u.loadAverage(),
            "Memory", u == null ? null : Output.memory(u.memoryUsedMb()) + " of " + Output.memory(u.memoryTotalMb()),
            "Disk", u == null ? null : Output.memory(u.diskUsedMb()) + " of " + Output.memory(u.diskTotalMb()),
            "Allocated", Output.memory(r.allocation().allocatedMemoryMb()) + " of " + Output.memory(r.allocation().allocatableMemoryMb()),
            "Instances", r.allocation().servers() + " servers, " + r.allocation().proxies() + " proxies", "Ports", r.limits().portStart() + "-" + r.limits().portEnd(),
            "Last heartbeat", Output.time(r.lastHeartbeat())));
    }

    @Command(description = "Register a root server and print the command that joins it")
    public void register(@Parameters(paramLabel = "NAME") String name,
                         @Option(names = "--public-address", description = "Address players use for proxies on it") String publicAddress,
                         @Option(names = "--private-address", description = "Address other roots use to reach its servers") String privateAddress,
                         @Option(names = "--network", description = "Roots with the same value reach each other by private address") String network,
                         @Option(names = "--region", description = "Region such as eu") String region,
                         @Option(names = "--tag", description = "Tag; repeat it for several") List<String> tags,
                         @Option(names = "--group", description = "Root group; repeat it for several") List<String> groups,
                         @Option(names = "--priority", description = "Higher values are preferred") Integer priority,
                         @Option(names = "--ports", paramLabel = "START-END", description = "Ports for servers (default: 30000-30999)") String ports) {
        RootLimits limits = null;
        if (ports != null) {
            if (!ports.matches("\\d{1,5}-\\d{1,5}")) {
                throw new CliException(CliException.USAGE, "--ports must look like 30000-30999");
            }
            var range = ports.split("-");
            limits = new RootLimits(0, 0, 0, 0, Integer.parseInt(range[0]), Integer.parseInt(range[1]));
        }
        show(cli.await(cli.client().roots().register(new RootRequest(name, null, publicAddress, privateAddress, network, region, null, null, tags, groups, priority,
            null, limits))));
    }

    @Command(description = "Print a new join command, for a reinstalled machine")
    public void enroll(@Parameters(paramLabel = "NAME") String name) {
        show(cli.await(cli.client().roots().renewEnrollment(name)));
    }

    private void show(Enrollment enrollment) {
        cli.out.result(enrollment, () -> {
            cli.out.note("Run this on the machine. It works once and expires " + Output.time(enrollment.expiresAt()) + ":");
            cli.out.line(enrollment.command());
        });
    }

    @Command(description = "Place nothing new on a root; what runs keeps running")
    public void maintenance(@Parameters(index = "0", paramLabel = "NAME") String name,
                            @Parameters(index = "1", arity = "0..1", defaultValue = "on", paramLabel = "on|off") String mode) {
        report(cli.await(cli.client().roots().maintenance(name, GroupCommands.on(mode))));
    }

    @Command(description = "Move servers to other roots")
    public void drain(@Parameters(index = "0", paramLabel = "NAME") String name,
                      @Parameters(index = "1", arity = "0..1", defaultValue = "on", paramLabel = "on|off") String mode) {
        boolean on = GroupCommands.on(mode);
        if (on) {
            cli.confirm("Players on dynamic servers of " + name + " are moved. Drain it?");
        }
        report(cli.await(cli.client().roots().drain(name, on)));
    }

    @Command(description = "Use a root again")
    public void enable(@Parameters(paramLabel = "NAME") String name) {
        report(cli.await(cli.client().roots().enable(name)));
    }

    @Command(description = "Take a root out of use")
    public void disable(@Parameters(paramLabel = "NAME") String name) {
        report(cli.await(cli.client().roots().disable(name)));
    }

    private void report(RootView root) {
        cli.out.result(root, () -> cli.out.success(root.name() + " is now " + cli.out.state(root.state())));
    }

    @Command(description = "Remove a root from the cloud")
    public void delete(@Parameters(paramLabel = "NAME") String name,
                       @Option(names = "--force", description = "Also forget servers that are still on it") boolean force) {
        cli.confirm("Remove root " + name + (force ? " and everything on it?" : "?"));
        cli.await(cli.client().roots().delete(name, force));
        cli.out.success("Removed " + name);
    }

    @Command(description = "Show usage over time")
    public void metrics(@Parameters(paramLabel = "NAME") String name,
                        @Option(names = "--range", defaultValue = "1h", description = "Such as 30m, 6h or 7d (default: ${DEFAULT-VALUE})") String range) {
        History.print(cli, cli.await(cli.client().roots().statistics(name, range)));
    }
}
