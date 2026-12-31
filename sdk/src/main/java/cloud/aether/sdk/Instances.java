package cloud.aether.sdk;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.CommandRequest;
import cloud.aether.api.model.CrashReport;
import cloud.aether.api.model.CreateBackupRequest;
import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.FileContent;
import cloud.aether.api.model.FileEntry;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.LogLines;
import cloud.aether.api.model.MetricSeries;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.UpdateInstanceRequest;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.body;
import static cloud.aether.sdk.Transport.encode;
import static cloud.aether.sdk.Transport.query;

/** Servers or proxies. An id or a name identifies an instance. */
public final class Instances {
    private final Transport http;
    private final String path;
    private final InstanceKind kind;

    Instances(Transport http, String path, InstanceKind kind) {
        this.http = http;
        this.path = path;
        this.kind = kind;
    }

    public InstanceKind kind() {
        return kind;
    }

    public CompletableFuture<List<InstanceView>> list() {
        return http.list(path, InstanceView.class);
    }

    /** Filters may be null. */
    public CompletableFuture<List<InstanceView>> list(String group, String root, InstanceState state) {
        return http.list(path + query("group", group, "root", root, "state", state), InstanceView.class);
    }

    private String one(String id) {
        return path + "/" + encode(id);
    }

    public CompletableFuture<InstanceView> get(String id) {
        return http.get(one(id), InstanceView.class);
    }

    /** Creates instances of a group. The answer comes before they run; subscribe to {@code ServerStarted} to know when. */
    public CompletableFuture<List<InstanceView>> create(CreateInstanceRequest request) {
        return http.call("POST", path, request, Transport.listOf(InstanceView.class));
    }

    /** Creates and starts one instance on the best root. */
    public CompletableFuture<InstanceView> create(String group) {
        return create(new CreateInstanceRequest(group, null, 1, true)).thenApply(List::getFirst);
    }

    public CompletableFuture<InstanceView> update(String id, UpdateInstanceRequest request) {
        return http.send("PATCH", one(id), request, InstanceView.class);
    }

    public CompletableFuture<InstanceView> start(String id) {
        return http.send("POST", one(id) + "/start", null, InstanceView.class);
    }

    public CompletableFuture<InstanceView> stop(String id) {
        return stop(id, false);
    }

    /** {@code force} ends the process without waiting for it to save. */
    public CompletableFuture<InstanceView> stop(String id, boolean force) {
        return http.send("POST", one(id) + "/stop", body("force", force), InstanceView.class);
    }

    public CompletableFuture<InstanceView> restart(String id) {
        return http.send("POST", one(id) + "/restart", null, InstanceView.class);
    }

    /** Stops the instance and removes its files. */
    public CompletableFuture<InstanceView> delete(String id) {
        return http.send("DELETE", one(id), null, InstanceView.class);
    }

    public CompletableFuture<LogLines> logs(String id, int lines) {
        return http.get(one(id) + "/logs" + query("lines", lines), LogLines.class);
    }

    /** Sends a line to the console. */
    public CompletableFuture<Void> command(String id, String line) {
        return http.run("POST", one(id) + "/command", new CommandRequest(line));
    }

    /** {@code range} such as {@code 30m}, {@code 6h} or {@code 7d}. */
    public CompletableFuture<MetricSeries> statistics(String id, String range) {
        return http.get(one(id) + "/statistics" + query("range", range), MetricSeries.class);
    }

    public CompletableFuture<List<PlayerView>> players(String id) {
        return http.list(one(id) + "/players", PlayerView.class);
    }

    public CompletableFuture<List<CrashReport>> crashes(String id) {
        return http.list(one(id) + "/crashes", CrashReport.class);
    }

    /** Backups of a persistent instance, newest first. */
    public CompletableFuture<List<BackupView>> backups(String id) {
        return http.list(one(id) + "/backups", BackupView.class);
    }

    /** Copies the files of a persistent instance, which may run. The answer comes at once: the backup is {@code RUNNING} until it is finished. */
    public CompletableFuture<BackupView> backup(String id, String note) {
        return http.send("POST", one(id) + "/backups", new CreateBackupRequest(note), BackupView.class);
    }

    public CompletableFuture<List<FileEntry>> files(String id, String directory) {
        return http.list(one(id) + "/files" + query("path", directory), FileEntry.class);
    }

    public CompletableFuture<FileContent> readFile(String id, String file) {
        return http.get(one(id) + "/files/content" + query("path", file), FileContent.class);
    }

    /** {@code content.sha256()} is the hash from reading the file; the call fails if the file has changed since. */
    public CompletableFuture<FileContent> writeFile(String id, FileContent content) {
        return http.send("PUT", one(id) + "/files/content", content, FileContent.class);
    }
}
