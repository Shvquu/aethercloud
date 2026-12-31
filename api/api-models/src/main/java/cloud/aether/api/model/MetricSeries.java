package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Historical measurements of a root, an instance or the whole network. */
public record MetricSeries(String subjectType, String subjectId, int stepSeconds, List<Point> points) {
    public record Point(Instant at, Map<String, Double> values) {
    }
}
