package cloud.aether.cli;

import cloud.aether.sdk.Groups;
import picocli.CommandLine.Command;

@Command(name = "group", description = "Manage server groups")
final class GroupCommand extends GroupCommands {
    GroupCommand(Cli cli) {
        super(cli, false);
    }

    @Override
    protected Groups api() {
        return cli.client().groups();
    }
}
