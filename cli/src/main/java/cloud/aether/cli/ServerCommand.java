package cloud.aether.cli;

import cloud.aether.sdk.Instances;
import picocli.CommandLine.Command;

@Command(name = "server", description = "Manage servers")
final class ServerCommand extends InstanceCommands {
    ServerCommand(Cli cli) {
        super(cli, "server");
    }

    @Override
    protected Instances api() {
        return cli.client().servers();
    }
}
