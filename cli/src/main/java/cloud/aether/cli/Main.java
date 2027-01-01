package cloud.aether.cli;

import cloud.aether.common.AetherVersion;
import cloud.aether.common.config.ConfigLoader;
import cloud.aether.common.util.Json;
import picocli.AutoComplete;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ScopeType;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The {@code aether} command. */
@Command(name = "aether", description = "Controls an AETHER cloud", versionProvider = Main.Version.class, synopsisSubcommandLabel = "COMMAND",
    subcommands = {AccountCommands.Token.class, RootCommand.class, NodeCommand.class, GroupCommand.class, ServerCommand.class,
        ProxyCommand.class, BackupCommand.class, TemplateCommand.class, PlayerCommand.class, ModuleCommand.class,
        TunnelCommand.class})
public final class Main implements Runnable {
    static final class Version implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"aether " + AetherVersion.current()};
        }
    }

    private final Cli cli;
    @CommandLine.Spec
    private CommandLine.Model.CommandSpec spec;

    Main(Cli cli) {
        this.cli = cli;
    }

    // ---- options for every command -------------------------------------------------------------------------------

    @Option(names = "--json", scope = ScopeType.INHERIT, description = "Print results as JSON")
    void json(boolean value) {
        cli.out.json = value;
    }

    @Option(names = {"-q", "--quiet"}, scope = ScopeType.INHERIT, description = "Print only results; lists print only names")
    void quiet(boolean value) {
        cli.out.quiet = value;
    }

    @Option(names = {"-v", "--verbose"}, scope = ScopeType.INHERIT, description = "Print details about requests and errors")
    void verbose(boolean value) {
        cli.out.verbose = value;
    }

    @Option(names = "--no-color", scope = ScopeType.INHERIT, description = "Print without colors")
    void noColor(boolean value) {
        cli.out.color &= !value;
    }

    @Option(names = {"-y", "--yes"}, scope = ScopeType.INHERIT, description = "Do not ask for confirmation")
    void yes(boolean value) {
        cli.yes = value;
    }

    @Option(names = "--url", scope = ScopeType.INHERIT, paramLabel = "URL", description = "Controller address; several are separated by commas")
    void url(String value) {
        cli.url = value;
    }

    @Option(names = "--config", scope = ScopeType.INHERIT, paramLabel = "FILE", description = "Settings file of this client")
    void config(Path value) {
        cli.configFile = value;
    }

    @Option(names = {"-h", "--help"}, scope = ScopeType.INHERIT, usageHelp = true, description = "Show this help")
    private boolean help;

    @Option(names = {"-V", "--version"}, versionHelp = true, description = "Show the version")
    private boolean version;

    @Override
    public void run() {
        cli.out.raw(spec.commandLine().getUsageMessage());
    }

    // ---- general commands ----------------------------------------------------------------------------------------

    @Command(description = "Show help for a command, for example: aether help server logs")
    public void help(@Parameters(arity = "0..*", paramLabel = "COMMAND") List<String> path) {
        var command = spec.commandLine();
        for (var name : path == null ? List.<String>of() : path) {
            command = command.getSubcommands().get(name);
            if (command == null) {
                throw new CliException(CliException.USAGE, "There is no command '" + String.join(" ", path) + "'");
            }
        }
        cli.out.raw(command.getUsageMessage());
    }

    @Command(description = "Show the versions of client and controller")
    public void version() {
        var client = AetherVersion.current();
        if (cli.urls().isEmpty()) {
            cli.out.result(Map.of("client", client), () -> cli.out.details("Client", client));
            return;
        }
        var server = cli.await(cli.client().system().version());
        cli.out.result(Map.of("client", client, "controller", server), () -> cli.out.details("Client", client, "Controller", server.version(),
            "API", server.api(), "Minecraft", String.join(", ", server.minecraftVersions())));
    }

    @Command(description = "Show the state of the cloud")
    public int status() {
        var status = cli.await(cli.client().system().status());
        var total = cli.await(cli.client().system().statistics());
        cli.out.result(Map.of("status", status, "statistics", total), () -> cli.out.details(
            "Health", cli.out.state(status.health()), "Controller", status.controllerId() + " " + status.version() + ", up " + Output.since(status.startedAt()),
            "Roots", total.rootsOnline() + " of " + total.roots() + " online", "Servers", total.serversRunning() + " of " + total.servers() + " running",
            "Proxies", total.proxiesRunning() + " of " + total.proxies() + " running", "Players", total.players(),
            "CPU", Output.percent(total.cpuPercent()) + " of " + total.cpuCores() + " cores",
            "Memory", Output.memory(total.memoryUsedMb()) + " used, " + Output.memory(total.memoryAllocatedMb()) + " allocated, " + Output.memory(total.memoryTotalMb()) + " total",
            "Alerts", status.openAlerts() == 0 ? "none" : cli.out.style(status.openAlerts() + " open", Output.Style.YELLOW)));
        return "DOWN".equals(status.health()) ? CliException.FAILED : 0;
    }

    @Command(description = "Sign in and remember the session. Reads the password from standard input in scripts.")
    public void login(@Option(names = {"-u", "--username"}, description = "Account name") String username,
                      @Option(names = "--token", description = "Store an API token, read from standard input, instead of signing in") boolean token,
                      @Option(names = "--ca-certificate", paramLabel = "FILE", description = "PEM file with the certificate of the controller") Path certificate) {
        var config = cli.config();
        if (certificate != null) {
            config = config.withCaCertificate(certificate.toAbsolutePath().toString());
            config.save(cli.configFile());
        }
        if (cli.urls().isEmpty()) {
            cli.url = cli.ask("Controller URL: ");
        }
        var urls = cli.urls();
        for (var address : urls) {
            if (address.startsWith("http://") && !address.matches("http://(localhost|127\\.0\\.0\\.1|\\[::1])(:\\d+)?/?")) {
                cli.out.warn(address + " is not encrypted: password and token can be read on the way");
            }
        }
        String secret;
        if (token) {
            secret = cli.askPassword("API token: ");
        } else {
            var name = username != null ? username : cli.ask("Username: ");
            try (var client = cli.connect(null)) {
                secret = cli.await(client.accounts().login(name, cli.askPassword("Password: "))).token();
            }
        }
        try (var client = cli.connect(secret)) {
            var me = cli.await(client.accounts().me());
            config.withUrls(urls).withToken(secret).save(cli.configFile());
            cli.out.result(me, () -> cli.out.success("Signed in as " + me.username()));
        }
    }

    @Command(description = "End the session and forget the token")
    public void logout() {
        var config = cli.config();
        if (config.token() == null) {
            cli.out.note("Not signed in");
            return;
        }
        try (var client = cli.connect(config.token())) {
            cli.await(client.accounts().logout());
        } catch (CliException e) {
            cli.out.warn("The session could not be ended on the controller: " + e.getMessage());
        }
        config.withToken(null).save(cli.configFile());
        cli.out.success("Signed out");
    }

    @Command(description = "Show or change the settings of this client")
    public void config(@Parameters(arity = "0..1", paramLabel = "KEY", description = "url or ca-certificate") String key,
                       @Parameters(arity = "0..1", paramLabel = "VALUE", description = "New value; an empty one removes the setting") String value) {
        var config = cli.config();
        if (key == null) {
            var shown = Map.of("file", cli.configFile().toString(), "url", String.join(",", config.urls()), "ca-certificate",
                config.caCertificate() == null ? "" : config.caCertificate(), "signedIn", config.token() != null);
            cli.out.result(shown, () -> cli.out.details("File", cli.configFile(), "url", String.join(",", config.urls()), "ca-certificate", config.caCertificate(),
                "Token", config.token() == null ? "none" : "stored"));
            return;
        }
        if (!key.equals("url") && !key.equals("ca-certificate")) {
            throw new CliException(CliException.USAGE, "Unknown setting '" + key + "'; there are url and ca-certificate");
        }
        if (value == null) {
            cli.out.line(key.equals("url") ? String.join(",", config.urls()) : Output.text(config.caCertificate()));
            return;
        }
        var updated = key.equals("url") ? config.withUrls(value.isBlank() ? List.of() : Arrays.stream(value.split(",")).map(String::strip).toList())
            : config.withCaCertificate(value.isBlank() ? null : Path.of(value).toAbsolutePath().toString());
        updated.save(cli.configFile());
        cli.out.success("Saved " + key);
    }

    @Command(description = "Show or change the settings of the cloud")
    public void settings(@Option(names = "--name", description = "Name of the network") String name,
                         @Option(names = "--accept-eula", description = "Accept the Minecraft EULA (https://aka.ms/MinecraftEULA), which servers need to start") boolean eula,
                         @Option(names = "--stats-interval", paramLabel = "SECONDS", description = "Time between usage reports") Integer interval) {
        var current = cli.await(cli.client().system().settings());
        if (name != null || eula || interval != null) {
            current = cli.await(cli.client().system().updateSettings(new cloud.aether.api.model.NetworkSettings(name == null ? current.name() : name,
                eula || current.eulaAccepted(), interval == null ? current.statsIntervalSeconds() : interval)));
        }
        var shown = current;
        cli.out.result(shown, () -> cli.out.details("Name", shown.name(), "Minecraft EULA", shown.eulaAccepted() ? "accepted" : "not accepted",
            "Usage reports", "every " + shown.statsIntervalSeconds() + " seconds"));
    }

    @Command(description = "Follow the state of the cloud")
    public void monitor(@Option(names = "--interval", defaultValue = "2", description = "Seconds between updates (default: ${DEFAULT-VALUE})") int seconds,
                        @Option(names = "--once", description = "Print once and end") boolean once) throws InterruptedException {
        new Monitor(cli).run(Math.max(1, seconds), once || !cli.out.terminal());
    }

    @Command(description = "Print current metrics, or their history")
    public void metrics(@Option(names = "--range", description = "History such as 1h or 7d") String range,
                        @Option(names = "--prometheus", description = "Print the Prometheus text format") boolean prometheus) {
        if (prometheus) {
            cli.out.raw(cli.await(cli.client().system().prometheus()));
        } else if (range == null) {
            var total = cli.await(cli.client().system().statistics());
            cli.out.result(total, () -> cli.out.details("Players", total.players(), "CPU", Output.percent(total.cpuPercent()),
                "Memory", Output.memory(total.memoryUsedMb()) + " of " + Output.memory(total.memoryTotalMb()),
                "Disk", Output.memory(total.diskUsedMb()) + " of " + Output.memory(total.diskTotalMb()),
                "Network", "in " + total.rxBytesPerSecond() / 1024 + " KiB/s, out " + total.txBytesPerSecond() / 1024 + " KiB/s"));
        } else {
            History.print(cli, cli.await(cli.client().monitoring().metrics(range)));
        }
    }

    @Command(description = "Examine the installation for problems")
    public int diagnostics() {
        var findings = cli.await(cli.client().system().diagnostics());
        cli.out.result(findings, () -> {
            if (findings.isEmpty()) {
                cli.out.success("No problems found");
            }
            for (var f : findings) {
                cli.out.line(cli.out.state(f.severity()) + "  " + (f.subject() == null ? "" : f.subject() + ": ") + f.message());
                if (f.remedy() != null) {
                    cli.out.line(cli.out.style("    " + f.remedy(), Output.Style.DIM));
                }
            }
        });
        return findings.stream().anyMatch(f -> f.severity() == cloud.aether.api.model.AlertView.Severity.CRITICAL) ? CliException.FAILED : 0;
    }

    @Command(description = "Download the newest release and upgrade this machine to it. Needs root, for example with sudo")
    public int update(@Option(names = "--check", description = "Only show whether there is a newer release") boolean check,
                      @Option(names = "--to", paramLabel = "VERSION", description = "Install this release instead of the newest one") String version,
                      @Option(names = "--no-backup", description = "Do not save a backup of the controller first") boolean noBackup)
        throws java.io.IOException, InterruptedException {
        var arguments = new java.util.ArrayList<String>();
        if (check) {
            arguments.add("--check");
        }
        if (version != null) {
            arguments.addAll(List.of("--to", version));
        }
        if (noBackup) {
            arguments.add("--no-backup");
        }
        return MachineScript.run(MachineScript.find("update.sh"), arguments, """
            This works on a machine where install.sh has installed the controller, and on root servers as 'aether-node update'.
            In a container, pull the new image instead. For the command line alone, download the new release:
            https://github.com/Shvquu/aethercloud/releases/latest""");
    }

    @Command(description = "Print the completion script for bash and zsh, for example: source <(aether completion)")
    public void completion() {
        cli.out.raw(AutoComplete.bash("aether", spec.commandLine()));
    }

    // ---- start ---------------------------------------------------------------------------------------------------

    /** Runs one command without a terminal, for programs that embed the client. */
    public static int run(Map<String, String> env, java.io.Reader in, PrintWriter out, PrintWriter err, String... args) {
        try (var cli = new Cli(new Output(out, err, false, false), env, new BufferedReader(in), false)) {
            return execute(cli, out, err, args);
        }
    }

    private static int execute(Cli cli, PrintWriter out, PrintWriter err, String... args) {
        return commandLine(cli, out, err).execute(args);
    }

    static CommandLine commandLine(Cli cli, PrintWriter out, PrintWriter err) {
        var line = new CommandLine(new Main(cli), new CommandLine.IFactory() {
            @Override
            public <K> K create(Class<K> type) throws Exception {
                try {
                    return type.getDeclaredConstructor(Cli.class).newInstance(cli);
                } catch (NoSuchMethodException e) {
                    return CommandLine.defaultFactory().create(type);
                }
            }
        });
        line.setOut(out).setErr(err);
        line.setCaseInsensitiveEnumValuesAllowed(true);
        line.setColorScheme(CommandLine.Help.defaultColorScheme(cli.out.color ? CommandLine.Help.Ansi.ON : CommandLine.Help.Ansi.OFF));
        line.setExecutionExceptionHandler((e, command, parsed) -> {
            cli.out.progress("");
            if (e instanceof CliException known) {
                cli.out.error(known.getMessage());
                return known.exitCode();
            }
            cli.out.error(e instanceof java.nio.file.NoSuchFileException ? "File not found: " + e.getMessage()
                : e.getMessage() == null ? e.toString() : e.getMessage());
            if (cli.out.verbose) {
                e.printStackTrace(err);
            }
            return CliException.FAILED;
        });
        return line;
    }

    public static void main(String[] args) {
        var out = new PrintWriter(new java.io.OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        var err = new PrintWriter(new java.io.OutputStreamWriter(System.err, StandardCharsets.UTF_8), true);
        // Since Java 22 a console exists even without a terminal unless this provider is chosen.
        System.setProperty("jdk.console", "java.base");
        boolean terminal = System.console() != null;
        boolean color = terminal && System.getenv("NO_COLOR") == null && !"dumb".equals(System.getenv("TERM"));
        int code;
        try (var cli = new Cli(new Output(out, err, terminal, color), System.getenv(), new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)), terminal)) {
            code = execute(cli, out, err, args);
        }
        out.flush();
        err.flush();
        System.exit(code);
    }

    /** Reads a definition in YAML or JSON. Both {@code maxServers} and {@code max-servers} are understood. */
    static <T> T definition(String text, Class<T> type) {
        var node = camelCase(ConfigLoader.yamlToJson(text));
        return Json.mapper().readerFor(type).with(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(node);
    }

    private static tools.jackson.databind.JsonNode camelCase(tools.jackson.databind.JsonNode node) {
        if (node instanceof tools.jackson.databind.node.ArrayNode array) {
            var entries = Json.mapper().createArrayNode();
            array.forEach(entry -> entries.add(camelCase(entry)));
            return entries;
        }
        if (!(node instanceof tools.jackson.databind.node.ObjectNode object)) {
            return node;
        }
        var result = Json.mapper().createObjectNode();
        object.properties().forEach(e -> {
            var name = java.util.regex.Pattern.compile("-([a-z])").matcher(e.getKey()).replaceAll(m -> m.group(1).toUpperCase(java.util.Locale.ROOT));
            // The keys in these maps are names, not settings.
            result.set(name, Set.of("properties", "variables", "messages").contains(name) ? e.getValue() : camelCase(e.getValue()));
        });
        return result;
    }
}
