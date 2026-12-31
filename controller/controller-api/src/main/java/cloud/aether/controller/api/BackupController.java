package cloud.aether.controller.api;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RestoreBackupRequest;
import cloud.aether.controller.core.ControllerCore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Backups of all persistent servers and proxies, also of deleted ones. */
@RestController
@RequestMapping("/api/v1/backups")
class BackupController {
    private final ControllerCore core;

    BackupController(ControllerCore core) {
        this.core = core;
    }

    /** Newest first. */
    @GetMapping
    @RequirePermission(Permissions.INSTANCES_READ)
    List<BackupView> list() {
        return core.backups().list();
    }

    @GetMapping("/{id}")
    @RequirePermission(Permissions.INSTANCES_READ)
    BackupView get(@PathVariable String id) {
        return core.backups().get(id);
    }

    /** Replaces the files of a stopped instance. Accepted at once; the event BackupChanged tells the result. */
    @PostMapping("/{id}/restore")
    @RequirePermission(Permissions.INSTANCES_BACKUPS)
    @ResponseStatus(HttpStatus.ACCEPTED)
    BackupView restore(@PathVariable String id, @RequestBody(required = false) RestoreBackupRequest request, HttpServletRequest http) {
        var backup = core.backups().restore(id, request == null ? new RestoreBackupRequest(null, null) : request);
        Web.audit(http, "instance", backup.restoringTo());
        return backup;
    }

    @DeleteMapping("/{id}")
    @RequirePermission(Permissions.INSTANCES_BACKUPS)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String id, HttpServletRequest http) {
        Web.audit(http, "instance", core.backups().get(id).instanceName());
        core.backups().delete(id);
    }
}
