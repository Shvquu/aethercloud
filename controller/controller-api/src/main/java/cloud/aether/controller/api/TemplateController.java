package cloud.aether.controller.api;

import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.TemplateRequest;
import cloud.aether.api.model.TemplateView;
import cloud.aether.common.AetherException;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.core.RolloutService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/v1/templates")
class TemplateController {
    record RemoteVersion(String url, String sha256, String note) {
    }

    /**
     * @param version  version to roll out, or null for the active one
     * @param rollback return to the previous version if an instance does not start with the new one
     */
    record DeployRequest(Integer version, Boolean rollback) {
    }

    private final ControllerCore core;

    TemplateController(ControllerCore core) {
        this.core = core;
    }

    @GetMapping
    @RequirePermission(Permissions.TEMPLATES_READ)
    List<TemplateView> list() {
        return core.templates().list();
    }

    @PostMapping
    @RequirePermission(Permissions.TEMPLATES_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    TemplateView create(@RequestBody TemplateRequest request) {
        return core.templates().create(request);
    }

    @GetMapping("/{name}")
    @RequirePermission(Permissions.TEMPLATES_READ)
    TemplateView get(@PathVariable String name) {
        return core.templates().get(name);
    }

    @PatchMapping("/{name}")
    @RequirePermission(Permissions.TEMPLATES_WRITE)
    TemplateView update(@PathVariable String name, @RequestBody TemplateRequest request) {
        return core.templates().update(name, request);
    }

    @DeleteMapping("/{name}")
    @RequirePermission(Permissions.TEMPLATES_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String name) {
        core.templates().delete(name);
    }

    /** Uploads a new version: a zip archive as the request body. */
    @PostMapping(path = "/{name}/versions", consumes = {"application/zip", MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @RequirePermission(Permissions.TEMPLATES_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    TemplateView upload(@PathVariable String name, @RequestParam(required = false) String note, HttpServletRequest request) throws IOException {
        return core.templates().upload(name, request.getInputStream(), note, Web.require(request).auditName());
    }

    /** Adds a version that nodes download from an HTTPS server. */
    @PostMapping(path = "/{name}/versions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @RequirePermission(Permissions.TEMPLATES_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    TemplateView addRemote(@PathVariable String name, @RequestBody RemoteVersion version, HttpServletRequest request) {
        return core.templates().addRemoteVersion(name, version.url(), version.sha256(), version.note(), Web.require(request).auditName());
    }

    @GetMapping("/{name}/versions/{version}/archive")
    @RequirePermission(Permissions.TEMPLATES_READ)
    ResponseEntity<Resource> download(@PathVariable String name, @PathVariable int version) {
        var disposition = ContentDisposition.attachment().filename(core.templates().get(name).name() + "-" + version + ".zip").build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip")).header("Content-Disposition", disposition.toString())
            .body(new FileSystemResource(core.templates().archiveOf(name, version)));
    }

    /** Uses the version for instances that start from now on. */
    @PostMapping("/{name}/versions/{version}/activate")
    @RequirePermission(Permissions.TEMPLATES_WRITE)
    TemplateView activate(@PathVariable String name, @PathVariable int version) {
        return core.templates().activate(name, version);
    }

    /** Brings a version to running instances one by one. */
    @PostMapping("/{name}/deploy")
    @RequirePermission(Permissions.TEMPLATES_WRITE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    RolloutService.Rollout deploy(@PathVariable String name, @RequestBody(required = false) DeployRequest request) {
        return core.rollouts().deploy(name, request == null ? null : request.version(), request == null || request.rollback() == null || request.rollback());
    }

    @GetMapping("/{name}/deploy")
    @RequirePermission(Permissions.TEMPLATES_READ)
    RolloutService.Rollout rollout(@PathVariable String name) {
        return core.rollouts().find(name).orElseThrow(() -> AetherException.notFound("Rollout of template", name));
    }
}
