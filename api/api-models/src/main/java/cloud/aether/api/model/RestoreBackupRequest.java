package cloud.aether.api.model;

/**
 * @param target      id or name of a stopped persistent instance; null is the one the backup was made of
 * @param keepCurrent make a backup of the current files first, which is the default
 */
public record RestoreBackupRequest(String target, Boolean keepCurrent) {
    public RestoreBackupRequest {
        keepCurrent = keepCurrent == null || keepCurrent;
    }
}
