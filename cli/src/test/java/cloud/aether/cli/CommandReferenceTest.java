package cloud.aether.cli;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;
import picocli.CommandLine.Model.ArgSpec;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.ScopeType;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** The command reference in {@code documentation/CLI.md} is generated: {@code ./gradlew :cli:test -PupdateDocumentation}. */
class CommandReferenceTest {
    private static final Path DOCUMENT = Path.of("../documentation/CLI.md");
    private static final String BEGIN = "<!-- begin generated reference -->\n";
    private static final String END = "<!-- end generated reference -->";

    @Test
    void documentationListsEveryCommandAndOption() throws Exception {
        var text = Files.readString(DOCUMENT);
        int begin = text.indexOf(BEGIN) + BEGIN.length();
        int end = text.indexOf(END);
        var expected = reference();
        if (Boolean.getBoolean("aether.update-documentation")) {
            Files.writeString(DOCUMENT, text.substring(0, begin) + expected + text.substring(end));
            return;
        }
        assertThat(text.substring(begin, end)).isEqualTo(expected);
    }

    private static String reference() {
        var out = new StringBuilder();
        var writer = new PrintWriter(new StringWriter());
        var cli = new Cli(new Output(writer, writer, false, false), Map.of(), new BufferedReader(new StringReader("")), false);
        var root = Main.commandLine(cli, writer, writer).getCommandSpec();
        out.append("### General\n\n| Command | |\n| --- | --- |\n");
        new TreeMap<>(root.subcommands()).values().stream().filter(c -> c.getSubcommands().isEmpty()).forEach(c -> row(out, c));
        new TreeMap<>(root.subcommands()).values().stream().filter(c -> !c.getSubcommands().isEmpty()).forEach(c -> section(out, c));
        return out.append('\n').toString();
    }

    private static void section(StringBuilder out, CommandLine command) {
        var spec = command.getCommandSpec();
        out.append("\n### ").append(spec.qualifiedName()).append("\n\n").append(text(spec.usageMessage().description())).append(".\n\n| Command | |\n| --- | --- |\n");
        var children = new TreeMap<>(command.getSubcommands()).values();
        children.stream().filter(c -> c.getSubcommands().isEmpty()).forEach(c -> row(out, c));
        children.stream().filter(c -> !c.getSubcommands().isEmpty()).forEach(c -> section(out, c));
    }

    private static void row(StringBuilder out, CommandLine command) {
        CommandSpec spec = command.getCommandSpec();
        var parameters = spec.positionalParameters().stream().map(p -> {
            var label = p.paramLabel() + (p.arity().max() > 1 ? "…" : "");
            return " " + (p.arity().min() == 0 ? "[" + label + "]" : label);
        }).collect(Collectors.joining());
        out.append("| `").append(spec.qualifiedName()).append(parameters.replace("|", "\\|")).append("` | ").append(text(spec.usageMessage().description()));
        var arguments = new java.util.ArrayList<ArgSpec>(spec.positionalParameters());
        spec.options().stream().filter(o -> o.scopeType() != ScopeType.INHERIT && !o.inherited()).forEach(arguments::add);
        arguments.stream().filter(a -> a.isOption() || a.description().length > 0).forEach(a -> {
            var name = a.isOption() ? String.join("`, `", ((OptionSpec) a).names()) : a.paramLabel();
            var value = a.isOption() && a.arity().max() > 0 ? " " + placeholder((OptionSpec) a) : "";
            out.append("<br>`").append(name).append(value).append('`').append(a.description().length > 0 ? " " + text(a.description(), a) : "");
        });
        out.append(" |\n");
    }

    /** {@code --root-group} without a label of its own gets {@code GROUP}. */
    private static String placeholder(OptionSpec option) {
        return option.paramLabel().startsWith("<") ? option.longestName().replaceAll(".*-", "").toUpperCase(Locale.ROOT) : option.paramLabel();
    }

    private static String text(String[] lines) {
        return String.join(" ", lines).replace("|", "\\|").replaceAll("\\s*%n\\s*", " ");
    }

    private static String text(String[] description, ArgSpec argument) {
        Collection<String> values = argument.completionCandidates() == null ? java.util.List.of()
            : java.util.stream.StreamSupport.stream(argument.completionCandidates().spliterator(), false).toList();
        return text(description).replace("${DEFAULT-VALUE}", String.valueOf(argument.defaultValue())).replace("${COMPLETION-CANDIDATES}", String.join(", ", values));
    }
}
