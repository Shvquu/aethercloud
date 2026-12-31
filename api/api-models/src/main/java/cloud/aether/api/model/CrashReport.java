package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;

public record CrashReport(String id, String instanceId, String instanceName, String group, String rootId, Integer exitCode, String reason,
                          List<String> logTail, Instant at) {
}
