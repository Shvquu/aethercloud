package cloud.aether.controller.database;

import cloud.aether.api.model.BackupView;

import java.time.Instant;

/** @param changedAt last change of the state by the controller */
public record Backup(BackupView view, Instant changedAt) {
    public String id() {
        return view.id();
    }

    /** Whether a node is working on it. */
    public boolean isBusy() {
        return view.state() == BackupView.State.RUNNING || view.state() == BackupView.State.RESTORING;
    }

    public Backup withFailure(String error, Instant now) {
        var v = view;
        return new Backup(new BackupView(v.id(), BackupView.State.FAILED, v.reason(), v.note(), v.instanceId(), v.instanceName(), v.kind(), v.group(), v.version(),
            v.rootId(), v.rootName(), v.sizeBytes(), v.dataBytes(), v.files(), v.warnings(), error, v.createdAt(), now, null, v.restoredAt()), now);
    }

    public Backup restoringTo(String instanceId, Instant now) {
        return ready(BackupView.State.RESTORING, null, instanceId, view.restoredAt(), now);
    }

    /** @param error null if the files are in place */
    public Backup restored(String error, Instant now) {
        return ready(BackupView.State.READY, error, null, error == null ? now : view.restoredAt(), now);
    }

    /** Undoes {@link #restoringTo} after the node has refused. */
    public Backup notRestored(Instant now) {
        return ready(BackupView.State.READY, null, null, view.restoredAt(), now);
    }

    private Backup ready(BackupView.State state, String error, String restoringTo, Instant restoredAt, Instant now) {
        var v = view;
        return new Backup(new BackupView(v.id(), state, v.reason(), v.note(), v.instanceId(), v.instanceName(), v.kind(), v.group(), v.version(), v.rootId(),
            v.rootName(), v.sizeBytes(), v.dataBytes(), v.files(), v.warnings(), error, v.createdAt(), v.finishedAt(), restoringTo, restoredAt), now);
    }
}
