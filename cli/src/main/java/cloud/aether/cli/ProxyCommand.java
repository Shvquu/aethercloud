package cloud.aether.cli;

import cloud.aether.api.model.ClientOrigin;
import cloud.aether.sdk.Groups;
import cloud.aether.sdk.Instances;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.List;

@Command(name = "proxy", description = "Manage proxies and proxy groups", subcommands = ProxyCommand.Group.class)
final class ProxyCommand extends InstanceCommands {
    ProxyCommand(Cli cli) {
        super(cli, "proxy");
    }

    @Override
    protected Instances api() {
        return cli.client().proxies();
    }

    @Command(name = "group", description = "Manage proxy groups")
    static final class Group extends GroupCommands {
        Group(Cli cli) {
            super(cli, true);
        }

        @Override
        protected Groups api() {
            return cli.client().proxyGroups();
        }

        @Command(description = "Show which proxies should get new players, best first")
        public void endpoints(@Parameters(paramLabel = "NAME") String name,
                              @Option(names = "--strategy", description = "Instead of the one of the group") String strategy,
                              @Option(names = "--from-region", description = "Where the players are") String region) {
            var endpoints = cli.await(api().endpoints(name, strategy, new ClientOrigin(region, null, null)));
            cli.out.result(endpoints, () -> cli.out.table(List.of("NAME", "ADDRESS", "ROOT", "REGION", "PLAYERS", "LOAD"), endpoints.stream().map(e ->
                Output.cells(e.name(), e.address() + ":" + e.port(), e.root(), e.region(), e.players() + "/" + e.maxPlayers(), Output.percent(e.load()))).toList()));
        }
    }
}
