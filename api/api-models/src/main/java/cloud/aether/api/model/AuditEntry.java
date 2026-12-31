package cloud.aether.api.model;

import java.time.Instant;
import java.util.Map;

public record AuditEntry(long id, Instant at, String actor, String actorType, String ip, String action, String target, boolean success,
                         Map<String, Object> details) {
}
