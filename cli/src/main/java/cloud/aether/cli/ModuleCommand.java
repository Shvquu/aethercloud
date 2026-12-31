package cloud.aether.cli;

import cloud.aether.common.config.ConfigLoader;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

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

    @Command(description = "Change the settings of a module from a YAML or JSON file ('-' reads standard input)")
    public void configure(@Parameters(index = "0", paramLabel = "ID") String id, @Parameters(index = "1", paramLabel = "FILE") Path file) throws IOException {
        var module = cli.await(cli.client().modules().configure(id, document(file)));
        cli.out.result(module, () -> cli.out.success("Configured " + module.name()));
    }

    @Command(description = "Call an endpoint of a module, for example: aether module call cloudflare GET /records")
    public void call(@Parameters(index = "0", paramLabel = "ID") String id, @Parameters(index = "1", paramLabel = "METHOD") String method,
                     @Parameters(index = "2", paramLabel = "PATH") String path,
                     @Parameters(index = "3", arity = "0..1", paramLabel = "FILE", description = "YAML or JSON body, '-' for standard input") Path body)
        throws IOException {
        var result = cli.await(cli.client().modules().call(id, method.toUpperCase(Locale.ROOT), path, body == null ? null : document(body)));
        cli.out.result(result, () -> cli.out.raw(result == null || result.isMissingNode() || result.isNull() ? "" : ConfigLoader.jsonToYaml(result)));
    }

    private static JsonNode document(Path file) throws IOException {
        var text = file.toString().equals("-") ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8) : Files.readString(file);
        try {
            return ConfigLoader.yamlToJson(text);
        } catch (JacksonException e) {
            throw new CliException(CliException.USAGE, file + ": " + e.getOriginalMessage());
        }
    }
}
