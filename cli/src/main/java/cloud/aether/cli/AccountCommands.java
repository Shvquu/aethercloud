package cloud.aether.cli;

import cloud.aether.api.model.ApiTokenRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.util.List;

/** Commands around access to the API. */
final class AccountCommands {
    private AccountCommands() {
    }

    @Command(name = "token", description = "Manage API tokens")
    static final class Token {
        private final Cli cli;

        Token(Cli cli) {
            this.cli = cli;
        }

        @Command(description = "List API tokens")
        public void list() {
            var tokens = cli.await(cli.client().accounts().tokens());
            cli.out.result(tokens, () -> cli.out.table(List.of("ID", "NAME", "OWNER", "SCOPES", "EXPIRES", "LAST USED", "STATE"), tokens.stream().map(t ->
                Output.cells(t.id(), t.name(), t.owner(), Output.join(t.scopes()), t.expiresAt() == null ? "never" : Output.time(t.expiresAt()),
                    Output.time(t.lastUsedAt()), t.revokedAt() == null ? cli.out.state("ENABLED") : cli.out.state("DISABLED"))).toList()));
        }

        @Command(description = "Create an API token and print it once")
        public void create(@Parameters(paramLabel = "NAME") String name,
                           @Option(names = "--scope", required = true, description = "Permission such as instances.read or *; repeat it for several") List<String> scopes,
                           @Option(names = "--allow-ip", paramLabel = "ADDRESS", description = "Address or CIDR range that may use it") List<String> ips,
                           @Option(names = "--expires-in-days", paramLabel = "DAYS") Integer days) {
            var token = cli.await(cli.client().accounts().createToken(new ApiTokenRequest(name, scopes, ips, days)));
            cli.out.result(token, () -> {
                cli.out.note("Store this token now; it cannot be shown again:");
                cli.out.line(token.token());
            });
        }

        @Command(description = "Revoke an API token at once")
        public void revoke(@Parameters(paramLabel = "ID") String id) {
            cli.await(cli.client().accounts().revokeToken(id));
            cli.out.success("Revoked " + id);
        }
    }
}
