package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;

/**
 * A copy of the files of a persistent instance. It stays on the root where the instance ran, also when the instance is deleted.
 *
 * @param version    Minecraft or Velocity version at the time of the backup
 * @param sizeBytes  size of the archive
 * @param dataBytes  size of the files in it
 * @param note       why the backup was made by hand
 * @param warnings   what may be missing or inconsistent, for example files that changed while they were copied
 * @param error      why the backup, or the last attempt to restore it, failed
 * @param restoringTo id of the instance it is being restored to
 */
public record BackupView(String id, State state, Reason reason, String note, String instanceId, String instanceName,
                         InstanceKind kind, String group, String version, String rootId, String rootName, long sizeBytes, long dataBytes, int files,
                         List<String> warnings, String error, Instant createdAt, Instant finishedAt, String restoringTo, Instant restoredAt) {
    public enum State {
        RUNNING,
        READY,
        FAILED,
        /** Its files are being copied to an instance. */
        RESTORING
    }

    public enum Reason {
        MANUAL,
        SCHEDULED,
        /** The files that a restored backup has replaced. */
        BEFORE_RESTORE
    }

    public BackupView {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
