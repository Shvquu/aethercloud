package cloud.aether.api.model;

import java.time.Instant;

public record AlertView(String id, String rule, Severity severity, String subjectType, String subjectId, String subjectName, String message,
                        Instant openedAt, Instant resolvedAt) {
    public enum Severity {
        INFO,
        WARNING,
        CRITICAL
    }
}
