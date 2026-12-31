package cloud.aether.cli;

import cloud.aether.api.model.MetricSeries;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeSet;

/** Prints a metric series as one small chart per value. */
final class History {
    private static final String BARS = "▁▂▃▄▅▆▇█";
    private static final int WIDTH = 60;

    private History() {
    }

    static void print(Cli cli, MetricSeries series) {
        cli.out.result(series, () -> {
            var names = new TreeSet<String>();
            series.points().forEach(p -> names.addAll(p.values().keySet()));
            cli.out.table(List.of("METRIC", "MIN", "AVERAGE", "MAX", "LAST", "HISTORY"), names.stream().map(name -> {
                var values = series.points().stream().map(p -> p.values().get(name)).filter(Objects::nonNull).mapToDouble(Double::doubleValue).toArray();
                var summary = java.util.Arrays.stream(values).summaryStatistics();
                return Output.cells(name, number(summary.getMin()), number(summary.getAverage()), number(summary.getMax()), number(values[values.length - 1]),
                    cli.out.style(chart(values), Output.Style.PURPLE));
            }).toList());
        });
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, Math.abs(value) < 100 && value != Math.rint(value) ? "%.1f" : "%.0f", value);
    }

    static String chart(double[] values) {
        int width = Math.min(WIDTH, values.length);
        double max = java.util.Arrays.stream(values).max().orElse(0);
        var chart = new StringBuilder();
        for (int i = 0; i < width; i++) {
            int from = i * values.length / width;
            int to = Math.max(from + 1, (i + 1) * values.length / width);
            double average = java.util.Arrays.stream(values, from, to).average().orElse(0);
            chart.append(BARS.charAt(max <= 0 ? 0 : (int) Math.round(Math.max(0, average) / max * (BARS.length() - 1))));
        }
        return chart.toString();
    }
}
