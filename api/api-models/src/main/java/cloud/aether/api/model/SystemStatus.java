package cloud.aether.api.model;

import java.time.Instant;
import java.util.Map;

/** Health of the control plane. */
public record SystemStatus(String controllerId, boolean leader, long epoch, String version, String health, Map<String, String> components,
                           int openAlerts, Instant startedAt) {
}
