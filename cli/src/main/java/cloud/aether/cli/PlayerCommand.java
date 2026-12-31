package cloud.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.util.List;

@Command(name = "player", description = "See and move players")
final class PlayerCommand {
    private final Cli cli;

    PlayerCommand(Cli cli) {
        this.cli = cli;
    }

    @Command(description = "List online players")
    public void list() {
        var players = cli.await(cli.client().players().list());
        cli.out.result(players, () -> cli.out.table(List.of("NAME", "SERVER", "PROXY", "ONLINE", "UUID"), players.stream().map(p ->
            Output.cells(p.name(), p.serverName(), p.proxyName(), Output.since(p.connectedAt()), p.uuid())).toList()));
    }

    @Command(description = "Send a player to a server")
    public void send(@Parameters(index = "0", paramLabel = "PLAYER") String player, @Parameters(index = "1", paramLabel = "SERVER") String server) {
        cli.await(cli.client().players().send(player, server));
        cli.out.success("Sent " + player + " to " + server);
    }

    @Command(description = "Disconnect a player")
    public void kick(@Parameters(index = "0", paramLabel = "PLAYER") String player, @Parameters(index = "1..*", arity = "0..*", paramLabel = "REASON") List<String> reason) {
        cli.await(cli.client().players().kick(player, reason == null ? null : String.join(" ", reason)));
        cli.out.success("Disconnected " + player);
    }
}
