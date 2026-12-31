package cloud.aether.sdk;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.RestoreBackupRequest;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.encode;

/** Backups of persistent servers and proxies, also of deleted ones. {@link Instances#backup} makes them. */
public final class Backups {
    private final Transport http;

    Backups(Transport http) {
        this.http = http;
    }

    /** Newest first. */
    public CompletableFuture<List<BackupView>> list() {
        return http.list("/backups", BackupView.class);
    }

    public CompletableFuture<BackupView> get(String id) {
        return http.get("/backups/" + encode(id), BackupView.class);
    }

    /**
     * Replaces the files of a stopped instance, after a backup of the current ones unless {@code request} says otherwise. The answer
     * comes at once: the backup is {@code RESTORING} until the files are in place, or {@code error} tells why they are not.
     */
    public CompletableFuture<BackupView> restore(String id, RestoreBackupRequest request) {
        return http.send("POST", "/backups/" + encode(id) + "/restore", request, BackupView.class);
    }

    public CompletableFuture<Void> delete(String id) {
        return http.run("DELETE", "/backups/" + encode(id), null);
    }
}
