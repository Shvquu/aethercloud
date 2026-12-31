package cloud.aether.cli;

import cloud.aether.common.util.Json;

import java.io.PrintWriter;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Everything the client prints. Results go to stdout; progress and messages to stderr, so that results can be piped. */
final class Output {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final String CLEAR_LINE = "\r\u001b[2K";

    enum Style {
        GREEN("32"), YELLOW("33"), RED("31"), PURPLE("35"), DIM("2"), BOLD("1");

        private final String code;

        Style(String code) {
            this.code = code;
        }
    }

    private final PrintWriter out;
    private final PrintWriter err;
    private final boolean terminal;
    boolean color;
    boolean json;
    boolean quiet;
    boolean verbose;

    Output(PrintWriter out, PrintWriter err, boolean terminal, boolean color) {
        this.out = out;
        this.err = err;
        this.terminal = terminal;
        this.color = color;
    }

    boolean terminal() {
        return terminal;
    }

    // ---- results -------------------------------------------------------------------------------------------------

    /** Prints {@code value} as JSON in JSON mode, otherwise runs {@code human}. */
    void result(Object value, Runnable human) {
        if (json) {
            out.println(Json.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(value));
        } else {
            human.run();
        }
        out.flush();
    }

    void line(String text) {
        out.println(text);
        out.flush();
    }

    void raw(String text) {
        out.print(text);
        out.flush();
    }

    /** Names only in quiet mode, for use in scripts: the first column of each row. */
    void table(List<String> header, List<List<String>> rows) {
        if (quiet) {
            rows.forEach(r -> out.println(strip(r.getFirst())));
            return;
        }
        if (rows.isEmpty()) {
            note("Nothing to show");
            return;
        }
        var widths = new int[header.size()];
        for (int c = 0; c < widths.length; c++) {
            widths[c] = header.get(c).length();
            for (var row : rows) {
                widths[c] = Math.max(widths[c], strip(row.get(c)).length());
            }
        }
        out.println(style(row(header, widths), Style.DIM));
        rows.forEach(r -> out.println(row(r, widths)));
    }

    private static String row(List<String> cells, int[] widths) {
        var line = new StringBuilder();
        for (int c = 0; c < widths.length; c++) {
            line.append(cells.get(c));
            if (c < widths.length - 1) {
                line.append(" ".repeat(widths[c] - strip(cells.get(c)).length() + 2));
            }
        }
        return line.toString().stripTrailing();
    }

    /** Label and value pairs; null values are left out. */
    void details(Object... pairs) {
        int width = 0;
        for (int i = 0; i < pairs.length; i += 2) {
            width = Math.max(width, pairs[i].toString().length());
        }
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null && !pairs[i + 1].toString().isEmpty()) {
                out.println(style(String.format("%-" + (width + 2) + "s", pairs[i]), Style.DIM) + pairs[i + 1]);
            }
        }
    }

    // ---- messages ------------------------------------------------------------------------------------------------

    void success(String message) {
        if (!quiet && !json) {
            err.println(style("✓ ", Style.GREEN) + message);
            err.flush();
        }
    }

    void note(String message) {
        if (!quiet && !json) {
            err.println(style(message, Style.DIM));
            err.flush();
        }
    }

    void warn(String message) {
        err.println(style("! ", Style.YELLOW) + message);
        err.flush();
    }

    void error(String message) {
        err.println(style("✗ ", Style.RED) + message);
        err.flush();
    }

    void prompt(String text) {
        err.print(text);
        err.flush();
    }

    void debug(String message) {
        if (verbose) {
            err.println(style(message, Style.DIM));
            err.flush();
        }
    }

    /** Shows progress in place on a terminal and stays silent elsewhere. An empty text removes it. */
    void progress(String text) {
        if (terminal && !quiet && !json) {
            err.print(CLEAR_LINE + (text.isEmpty() ? "" : style("… ", Style.PURPLE) + text));
            err.flush();
        }
    }

    // ---- formatting ----------------------------------------------------------------------------------------------

    String style(String text, Style style) {
        return color ? "\u001b[" + style.code + "m" + text + "\u001b[0m" : text;
    }

    static String strip(String text) {
        return text.replaceAll("\u001b\\[[0-9;]*m", "");
    }

    /** Colors a state by its meaning. */
    String state(Object state) {
        if (state == null) {
            return "unknown";
        }
        var name = state.toString();
        return switch (name) {
            case "RUNNING", "ONLINE", "ENABLED", "UP", "COMPLETED", "READY" -> style(name, Style.GREEN);
            case "CRASHED", "LOST", "UNREACHABLE", "FAILED", "DOWN", "CRITICAL" -> style(name, Style.RED);
            case "STOPPED", "DISABLED", "INSTALLED", "INFO" -> style(name, Style.DIM);
            default -> style(name, Style.YELLOW);
        };
    }

    static String memory(long mb) {
        return mb >= 10_240 ? String.format(Locale.ROOT, "%.0f GiB", mb / 1024.0) : mb >= 1024 ? String.format(Locale.ROOT, "%.1f GiB", mb / 1024.0) : mb + " MiB";
    }

    static String percent(double value) {
        return String.format(Locale.ROOT, "%.0f%%", value);
    }

    static String time(Instant at) {
        return at == null ? "-" : TIME.format(at);
    }

    static String since(Instant at) {
        return at == null ? "-" : duration(Duration.between(at, Instant.now()));
    }

    static String duration(Duration value) {
        long seconds = Math.max(0, value.toSeconds());
        if (seconds < 60) {
            return seconds + "s";
        }
        if (seconds < 3600) {
            return seconds / 60 + "m " + seconds % 60 + "s";
        }
        if (seconds < 86_400) {
            return seconds / 3600 + "h " + seconds % 3600 / 60 + "m";
        }
        return seconds / 86_400 + "d " + seconds % 86_400 / 3600 + "h";
    }

    static String text(Object value) {
        return value == null || value.toString().isEmpty() ? "-" : value.toString();
    }

    static String join(List<?> values) {
        return values == null || values.isEmpty() ? "-" : String.join(", ", values.stream().map(String::valueOf).toList());
    }

    static List<String> cells(Object... values) {
        return new ArrayList<>(Arrays.stream(values).map(Output::text).toList());
    }
}
