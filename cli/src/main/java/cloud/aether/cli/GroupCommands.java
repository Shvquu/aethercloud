package cloud.aether.cli;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.PlacementSpec;
import cloud.aether.api.model.RoutingSpec;
import cloud.aether.api.model.ScalingSpec;
import cloud.aether.common.config.ConfigLoader;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.Json;
import cloud.aether.sdk.Groups;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Commands for server groups and proxy groups. */
abstract class GroupCommands {
    protected final Cli cli;
    private final boolean proxies;

    GroupCommands(Cli cli, boolean proxies) {
        this.cli = cli;
        this.proxies = proxies;
    }

    protected abstract Groups api();

    @Command(description = "List groups")
    public void list() {
        var groups = cli.await(api().list());
        cli.out.result(groups, () -> cli.out.table(List.of("NAME", "TYPE", "VERSION", "SERVERS", "MEMORY", "SCALING", "TEMPLATES", "STATE"), groups.stream().map(g ->
            Output.cells(g.name(), g.type(), g.minecraftVersion(), g.minServers() + "-" + g.maxServers(), Output.memory(g.memory().max()), scaling(g),
                Output.join(g.templates()), g.maintenance() ? cli.out.state("MAINTENANCE") : cli.out.state("ENABLED"))).toList()));
    }

    private static String scaling(GroupSpec group) {
        var scaling = group.scaling();
        return scaling.manualCount() != null ? "fixed at " + scaling.manualCount() : scaling.enabled() ? "automatic" : "off";
    }

    @Command(description = "Show one group")
    public void info(@Parameters(paramLabel = "NAME") String name) {
        var g = cli.await(api().get(name));
        cli.out.result(g, () -> cli.out.details("Name", g.name(), "Description", g.description(), "Software", g.type() + " " + g.minecraftVersion(),
            "Servers", g.minServers() + " to " + g.maxServers(), "Memory", Output.memory(g.memory().min()) + " to " + Output.memory(g.memory().max()),
            "Limits", Output.memory(g.resources().ramLimit()) + ", " + g.resources().cpuLimit() + " cores", "Scaling", scaling(g),
            "Players per server", g.scaling().maxPlayers(), "Templates", Output.join(g.templates()), "Persistent", g.persistent() ? "yes" : "no",
            "Root groups", g.placement().rootGroups().isEmpty() ? null : Output.join(g.placement().rootGroups()),
            "Regions", g.placement().regions().isEmpty() ? null : Output.join(g.placement().regions()),
            "Tags", g.placement().tags().isEmpty() ? null : Output.join(g.placement().tags()), "Routing", g.routing().strategy(),
            "Maintenance", g.maintenance() ? "yes" : "no"));
    }

    @Command(description = "Create a group from options, or from a file with 'apply'")
    public void create(@Parameters(paramLabel = "NAME") String name,
                       @Option(names = "--type", description = "Software: ${COMPLETION-CANDIDATES}") SoftwareType type,
                       @Option(names = "--minecraft", paramLabel = "VERSION", description = "Minecraft version, or the Velocity version of a proxy group") String version,
                       @Option(names = "--min", defaultValue = "1", description = "Servers that always run (default: ${DEFAULT-VALUE})") int min,
                       @Option(names = "--max", description = "Upper limit for scaling") Integer max,
                       @Option(names = "--memory", description = "Heap of one server in MiB") Integer memory,
                       @Option(names = "--template", description = "Template; repeat it for several, later ones win") List<String> templates,
                       @Option(names = "--max-players", description = "Players per server") Integer players,
                       @Option(names = "--scaling", description = "Start and stop servers by demand") boolean scaling,
                       @Option(names = "--persistent", description = "Servers keep their files and stay on their root") boolean persistent,
                       @Option(names = "--initial", description = "New players join this group") boolean initial,
                       @Option(names = "--root-group", description = "Only use roots of this group") List<String> rootGroups,
                       @Option(names = "--region", description = "Only use roots in this region") List<String> regions) {
        var software = type != null ? type : proxies ? SoftwareType.VELOCITY : SoftwareType.PAPER;
        if (version == null && !proxies) {
            throw new CliException(CliException.USAGE, "--minecraft is required, for example --minecraft 1.21.11");
        }
        var spec = new GroupSpec(name, software, version, null, null, min, max == null ? Math.max(1, min) : max,
            memory == null ? null : new GroupSpec.Memory(0, memory), null,
            new ScalingSpec(scaling, 0, players == null ? 0 : players, 0, 0, 0, 0, null), new PlacementSpec(null, null, rootGroups, regions, null, null), null,
            new RoutingSpec(null, initial, 0, null), templates, null, persistent, false, 0, null, null, null, null, null, null);
        var created = cli.await(api().create(spec));
        cli.out.result(created, () -> cli.out.success("Created group " + created.name()));
    }

    @Command(description = "Create or replace a group from a YAML or JSON file ('-' reads standard input)")
    public void apply(@Parameters(paramLabel = "FILE") Path file,
                      @Option(names = "--set-files-aside", description = "Allow a group to stop being persistent: at their next start, its servers begin with fresh files, and the previous ones are moved to 'discarded' on their root") boolean setFilesAside) throws IOException {
        var text = file.toString().equals("-") ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8) : Files.readString(file);
        GroupSpec spec;
        try {
            spec = Main.definition(text, GroupSpec.class);
        } catch (tools.jackson.core.JacksonException e) {
            throw new CliException(CliException.USAGE, file + ": " + e.getOriginalMessage());
        }
        if (spec.name() == null) {
            throw new CliException(CliException.USAGE, file + " does not contain a name");
        }
        boolean exists = cli.await(api().list()).stream().anyMatch(g -> g.name().equals(spec.name()));
        var saved = cli.await(exists ? api().update(spec, setFilesAside) : api().create(spec));
        cli.out.result(saved, () -> cli.out.success((exists ? "Updated" : "Created") + " group " + saved.name()));
    }

    @Command(description = "Print the definition as YAML, for 'apply'")
    public void export(@Parameters(paramLabel = "NAME") String name) {
        cli.out.raw(ConfigLoader.jsonToYaml(Json.tree(cli.await(api().get(name)))));
    }

    @Command(description = "Set the number of servers, or return to automatic")
    public void scale(@Parameters(index = "0", paramLabel = "NAME") String name, @Parameters(index = "1", paramLabel = "COUNT|auto") String count) {
        Integer target;
        try {
            target = count.equals("auto") ? null : Integer.valueOf(count);
        } catch (NumberFormatException e) {
            throw new CliException(CliException.USAGE, "COUNT must be a number or 'auto'");
        }
        var group = cli.await(api().scale(name, target));
        cli.out.result(group, () -> cli.out.success(group.name() + (target == null ? " scales automatically" : " is fixed at " + target)));
    }

    @Command(description = "Close a group for players, or open it again")
    public void maintenance(@Parameters(index = "0", paramLabel = "NAME") String name,
                            @Parameters(index = "1", arity = "0..1", defaultValue = "on", paramLabel = "on|off") String mode) {
        var group = cli.await(api().maintenance(name, on(mode)));
        cli.out.result(group, () -> cli.out.success("Maintenance of " + group.name() + " is " + (group.maintenance() ? "on" : "off")));
    }

    static boolean on(String mode) {
        return switch (mode) {
            case "on", "true" -> true;
            case "off", "false" -> false;
            default -> throw new CliException(CliException.USAGE, "Use 'on' or 'off'");
        };
    }

    @Command(description = "Delete a group")
    public void delete(@Parameters(paramLabel = "NAME") String name, @Option(names = "--force", description = "Also delete its servers and their files") boolean force) {
        cli.confirm("Delete group " + name + (force ? " with all servers and their files?" : "?"));
        cli.await(api().delete(name, force));
        cli.out.success("Deleted group " + name);
    }
}
