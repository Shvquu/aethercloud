package cloud.aether.controller.core;

import cloud.aether.common.config.Validatable;

import java.util.function.Consumer;

/**
 * Timing and retention of the control plane.
 *
 * @param degradedAfterSeconds    late heartbeats: the node gets no new work
 * @param unreachableAfterSeconds the node counts as failed and recovery starts
 * @param drainTimeoutSeconds     draining instances are removed after this time even with players
 */
public record CoreConfig(int degradedAfterSeconds, int unreachableAfterSeconds, int drainTimeoutSeconds, int enrollmentTokenHours,
                         Retention retention) implements Validatable {
    /** Days to keep data. */
    public record Retention(int rawMetricsHours, int metricsDays, int auditDays, int crashDays, int playerDays) {
        public Retention {
            rawMetricsHours = rawMetricsHours == 0 ? 6 : rawMetricsHours;
            metricsDays = metricsDays == 0 ? 90 : metricsDays;
            auditDays = auditDays == 0 ? 365 : auditDays;
            crashDays = crashDays == 0 ? 90 : crashDays;
            playerDays = playerDays == 0 ? 90 : playerDays;
        }
    }

    public CoreConfig {
        degradedAfterSeconds = degradedAfterSeconds == 0 ? 15 : degradedAfterSeconds;
        unreachableAfterSeconds = unreachableAfterSeconds == 0 ? 30 : unreachableAfterSeconds;
        drainTimeoutSeconds = drainTimeoutSeconds == 0 ? 600 : drainTimeoutSeconds;
        enrollmentTokenHours = enrollmentTokenHours == 0 ? 24 : enrollmentTokenHours;
        retention = retention == null ? new Retention(0, 0, 0, 0, 0) : retention;
    }

    public static CoreConfig defaults() {
        return new CoreConfig(0, 0, 0, 0, null);
    }

    @Override
    public void validate(Consumer<String> problems) {
        // Nodes send a heartbeat every 5 seconds; a lower limit would call healthy nodes degraded.
        if (degradedAfterSeconds < 10) {
            problems.accept("cluster.degraded-after-seconds must be at least 10");
        }
        if (unreachableAfterSeconds <= degradedAfterSeconds) {
            problems.accept("cluster.unreachable-after-seconds must be greater than cluster.degraded-after-seconds");
        }
        if (drainTimeoutSeconds < 0 || enrollmentTokenHours < 1) {
            problems.accept("cluster timeouts must be positive");
        }
    }
}
