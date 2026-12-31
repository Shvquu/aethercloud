package cloud.aether.controller.api;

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
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.UpdateInstanceRequest;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.database.Instance;
import cloud.aether.protocol.message.NodeMessages;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.util.List;

/** Operations that servers and proxies have in common. {@code id} accepts an id or a name. */
abstract class InstanceEndpoints {
    record StopRequest(boolean force) {
    }

    private final InstanceKind kind;
    private final ControllerCore core;

    InstanceEndpoints(InstanceKind kind, ControllerCore core) {
        this.kind = kind;
        this.core = core;
    }

    private Instance find(String id) {
        return core.view().requireInstance(kind, id);
    }

    private InstanceView view(Instance instance) {
        return core.view().view(instance);
    }

    @GetMapping
    @RequirePermission(Permissions.INSTANCES_READ)
    List<InstanceView> list(@RequestParam(required = false) String group, @RequestParam(required = false) String root, @RequestParam(required = false) InstanceState state) {
        return core.view().instances(kind).stream()
            .filter(i -> group == null || i.group().equalsIgnoreCase(group))
            .filter(i -> root == null || root.equalsIgnoreCase(i.rootName()) || root.equals(i.rootId()))
            .filter(i -> state == null || i.state() == state).toList();
    }

    @PostMapping
    @RequirePermission(Permissions.INSTANCES_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    List<InstanceView> create(@RequestBody CreateInstanceRequest request) {
        return core.instances().create(kind, request).stream().map(this::view).toList();
    }

    @GetMapping("/{id}")
    @RequirePermission(Permissions.INSTANCES_READ)
    InstanceView get(@PathVariable String id) {
        return view(find(id));
    }

    @PatchMapping("/{id}")
    @RequirePermission(Permissions.INSTANCES_WRITE)
    InstanceView update(@PathVariable String id, @RequestBody UpdateInstanceRequest request) {
        return view(core.instances().update(find(id), request));
    }

    /** Stops the instance and removes its files. Accepted immediately; the event ServerDeleted follows. */
    @DeleteMapping("/{id}")
    @RequirePermission(Permissions.INSTANCES_WRITE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    InstanceView delete(@PathVariable String id) {
        return view(core.instances().delete(find(id)));
    }

    @PostMapping("/{id}/start")
    @RequirePermission(Permissions.INSTANCES_WRITE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    InstanceView start(@PathVariable String id) {
        return view(core.instances().start(find(id)));
    }

    @PostMapping("/{id}/stop")
    @RequirePermission(Permissions.INSTANCES_WRITE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    InstanceView stop(@PathVariable String id, @RequestBody(required = false) StopRequest request) {
        return view(core.instances().stop(find(id), request != null && request.force()));
    }

    @PostMapping("/{id}/restart")
    @RequirePermission(Permissions.INSTANCES_WRITE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    InstanceView restart(@PathVariable String id) {
        return view(core.instances().restart(find(id)));
    }

    @GetMapping("/{id}/logs")
    @RequirePermission(Permissions.INSTANCES_CONSOLE)
    LogLines logs(@PathVariable String id, @RequestParam(defaultValue = "200") int lines) {
        return core.instances().logs(find(id), lines).join();
    }

    @PostMapping("/{id}/command")
    @RequirePermission(Permissions.INSTANCES_CONSOLE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    void command(@PathVariable String id, @RequestBody CommandRequest request, HttpServletRequest http) {
        Web.audit(http, "command", String.valueOf(request.command()));
        core.instances().command(find(id), request.command()).join();
    }

    @GetMapping("/{id}/statistics")
    @RequirePermission(Permissions.MONITORING_READ)
    MetricSeries statistics(@PathVariable String id, @RequestParam(defaultValue = "1h") String range) {
        return core.monitoring().history("instance", find(id).id(), Ranges.parse(range));
    }

    @GetMapping("/{id}/players")
    @RequirePermission(Permissions.PLAYERS_READ)
    List<PlayerView> players(@PathVariable String id) {
        return core.players().on(find(id));
    }

    @GetMapping("/{id}/crashes")
    @RequirePermission(Permissions.INSTANCES_READ)
    List<CrashReport> crashes(@PathVariable String id, @RequestParam(defaultValue = "20") int limit) {
        return core.instanceRepository().findCrashes(find(id).id(), Ranges.limit(limit, 200));
    }

    @GetMapping("/{id}/files")
    @RequirePermission(Permissions.INSTANCES_FILES)
    List<FileEntry> files(@PathVariable String id, @RequestParam(defaultValue = "") String path) {
        var instance = find(id);
        return core.instances().send(instance, new NodeMessages.ListFiles(instance.id(), path), NodeMessages.FileListing.class).join().entries();
    }

    @GetMapping("/{id}/files/content")
    @RequirePermission(Permissions.INSTANCES_FILES)
    FileContent readFile(@PathVariable String id, @RequestParam String path) {
        var instance = find(id);
        return core.instances().send(instance, new NodeMessages.ReadFile(instance.id(), path), FileContent.class).join();
    }

    /** Writes a text file. {@code sha256} must be the value from reading it, so that concurrent changes are not lost. */
    @PutMapping("/{id}/files/content")
    @RequirePermission(Permissions.INSTANCES_FILES)
    FileContent writeFile(@PathVariable String id, @RequestBody FileContent file, HttpServletRequest http) {
        Web.audit(http, "path", String.valueOf(file.path()));
        var instance = find(id);
        return core.instances().send(instance, new NodeMessages.WriteFile(instance.id(), file), FileContent.class).join();
    }

    /** Newest first. */
    @GetMapping("/{id}/backups")
    @RequirePermission(Permissions.INSTANCES_READ)
    List<BackupView> backups(@PathVariable String id) {
        return core.backups().list(find(id));
    }

    /** Copies the files of a persistent instance. Accepted at once; the event BackupChanged tells the result. */
    @PostMapping("/{id}/backups")
    @RequirePermission(Permissions.INSTANCES_BACKUPS)
    @ResponseStatus(HttpStatus.ACCEPTED)
    BackupView createBackup(@PathVariable String id, @RequestBody(required = false) CreateBackupRequest request, HttpServletRequest http) {
        var backup = core.backups().create(find(id), request == null ? null : request.note());
        Web.audit(http, "backup", backup.id());
        return backup;
    }
}
