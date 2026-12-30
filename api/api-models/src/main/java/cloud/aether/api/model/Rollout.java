package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;

/** Progress of bringing a template version to running instances one by one. */
public record Rollout(String template, int version, Status status, List<String> planned, List<String> updated, String error, Instant startedAt,
                      Instant finishedAt) {
    public enum Status {
        RUNNING,
        COMPLETED,
        FAILED,
        /** Failed, and the previous version was activated and the updated instance restarted with it. */
        ROLLED_BACK
    }
}
