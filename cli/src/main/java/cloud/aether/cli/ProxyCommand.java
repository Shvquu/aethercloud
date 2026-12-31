package cloud.aether.cli;

import cloud.aether.sdk.Groups;
import cloud.aether.sdk.Instances;
import picocli.CommandLine.Command;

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
    }
}
