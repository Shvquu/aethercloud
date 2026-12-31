package cloud.aether.api.model;

/** @param note why the backup is made; may be null */
public record CreateBackupRequest(String note) {
}
