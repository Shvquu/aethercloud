package cloud.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.util.List;

@Command(name = "module", description = "Manage controller modules")
final class ModuleCommand {
    private final Cli cli;

    ModuleCommand(Cli cli) {
        this.cli = cli;
    }

    @Command(description = "List installed modules")
    public void list() {
        var modules = cli.await(cli.client().modules().list());
        cli.out.result(modules, () -> cli.out.table(List.of("ID", "NAME", "VERSION", "STATE", "PROBLEM"), modules.stream().map(m ->
            Output.cells(m.id(), m.name(), m.version(), cli.out.state(m.state()), m.error())).toList()));
    }

    @Command(description = "Enable a module")
    public void enable(@Parameters(paramLabel = "ID") String id) {
        var module = cli.await(cli.client().modules().enable(id));
        cli.out.result(module, () -> cli.out.success("Enabled " + module.name()));
    }

    @Command(description = "Disable a module")
    public void disable(@Parameters(paramLabel = "ID") String id) {
        var module = cli.await(cli.client().modules().disable(id));
        cli.out.result(module, () -> cli.out.success("Disabled " + module.name()));
    }
}
