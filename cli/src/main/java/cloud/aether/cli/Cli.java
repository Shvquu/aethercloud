package cloud.aether.cli;

import cloud.aether.sdk.AetherApiException;
import cloud.aether.sdk.AetherClient;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** State shared by the commands of one invocation. */
final class Cli implements AutoCloseable {
    final Output out;
    private final Map<String, String> env;
    private final BufferedReader in;
    private final boolean interactive;
    Path configFile;
    String url;
    boolean yes;
    private AetherClient client;

    Cli(Output out, Map<String, String> env, BufferedReader in, boolean interactive) {
        this.out = out;
        this.env = env;
        this.in = in;
        this.interactive = interactive;
    }

    // ---- connection ----------------------------------------------------------------------------------------------

    Path configFile() {
        return configFile != null ? configFile : CliConfig.defaultFile(env);
    }

    CliConfig config() {
        return CliConfig.load(configFile());
    }

    List<String> urls() {
        var chosen = url != null ? url : env.get("AETHER_URL");
        return chosen != null ? Arrays.stream(chosen.split(",")).map(String::strip).toList() : config().urls();
    }

    AetherClient client() {
        if (client == null) {
            var token = env.get("AETHER_TOKEN") != null ? env.get("AETHER_TOKEN") : config().token();
            if (token == null) {
                throw new CliException(CliException.DENIED, "Not signed in. Run 'aether login', or set AETHER_TOKEN to an API token.");
            }
            client = connect(token);
        }
        return client;
    }

    AetherClient connect(String token) {
        var urls = urls();
        if (urls.isEmpty()) {
            throw new CliException(CliException.USAGE, "No controller configured. Run 'aether login --url https://…' or set AETHER_URL.");
        }
        out.debug("Controllers: " + String.join(", ", urls));
        try {
            var builder = AetherClient.builder().userAgent("aether-cli/" + cloud.aether.common.AetherVersion.current()).token(token);
            urls.forEach(builder::url);
            if (config().caCertificate() != null) {
                builder.trustCertificates(Path.of(config().caCertificate()));
            }
            return builder.build();
        } catch (IllegalArgumentException | IOException e) {
            throw new CliException(CliException.USAGE, e.getMessage());
        }
    }

    /** Waits for a call and turns its failure into a message. */
    <T> T await(CompletableFuture<T> call) {
        try {
            return call.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof AetherApiException api) {
                out.debug("Status " + api.status() + ", code " + api.code() + ", request " + api.requestId());
                var message = new StringBuilder(api.getMessage());
                api.details().forEach(d -> message.append("\n  - ").append(d));
                throw new CliException(switch (api.code()) {
                    case "UNAUTHENTICATED", "FORBIDDEN" -> CliException.DENIED;
                    case "UNREACHABLE", "TIMEOUT", "NOT_LEADER" -> CliException.UNREACHABLE;
                    default -> CliException.FAILED;
                }, message.toString());
            }
            throw new CliException(CliException.FAILED, String.valueOf(e.getCause() == null ? e : e.getCause().getMessage()));
        }
    }

    // ---- input ---------------------------------------------------------------------------------------------------

    /** Asks before something that cannot be undone. Without a terminal the answer has to be given with --yes. */
    void confirm(String question) {
        if (yes) {
            return;
        }
        if (!interactive) {
            throw new CliException(CliException.USAGE, question + " Repeat the command with --yes to confirm.");
        }
        var answer = ask(question + " [y/N] ");
        if (!answer.equalsIgnoreCase("y") && !answer.equalsIgnoreCase("yes")) {
            throw new CliException(CliException.FAILED, "Cancelled");
        }
    }

    String ask(String prompt) {
        try {
            if (interactive) {
                out.prompt(prompt);
            }
            var line = in.readLine();
            if (line == null) {
                throw new CliException(CliException.USAGE, "No input for: " + prompt.strip());
            }
            return line.strip();
        } catch (IOException e) {
            throw new CliException(CliException.FAILED, e.getMessage());
        }
    }

    /** Reads a password without showing it, or from standard input in scripts. */
    String askPassword(String prompt) {
        var console = System.console();
        if (interactive && console != null) {
            var password = console.readPassword("%s", prompt);
            if (password != null) {
                return new String(password);
            }
        }
        return ask(prompt);
    }

    @Override
    public void close() {
        if (client != null) {
            client.close();
        }
    }
}
