package cloud.aether.controller.api;

import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.ProxyEndpoint;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.core.GroupService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

/** Proxy groups. */
@RestController
@RequestMapping("/api/v1/proxy-groups")
class ProxyGroupController {
    record Toggle(Boolean enabled) {
    }

    /** {@code count} null returns to automatic scaling. */
    record Scale(Integer count) {
    }

    private static final InstanceKind KIND = InstanceKind.PROXY;
    private final ControllerCore core;

    ProxyGroupController(ControllerCore core) {
        this.core = core;
    }

    @GetMapping
    @RequirePermission(Permissions.GROUPS_READ)
    List<GroupSpec> list() {
        return core.groups().list(KIND);
    }

    @PostMapping
    @RequirePermission(Permissions.GROUPS_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    GroupSpec create(@RequestBody GroupSpec spec, HttpServletRequest http) {
        GroupService.checkGrants(null, spec, Web.require(http).permissions());
        return core.groups().create(KIND, spec);
    }

    @GetMapping("/{name}")
    @RequirePermission(Permissions.GROUPS_READ)
    GroupSpec get(@PathVariable String name) {
        return core.groups().get(KIND, name);
    }

    /**
     * Replaces the definition. Instances pick most changes up when they restart.
     *
     * @param setFilesAside confirms that instances of a group that is no longer persistent begin with fresh files
     */
    @PutMapping("/{name}")
    @RequirePermission(Permissions.GROUPS_WRITE)
    GroupSpec update(@PathVariable String name, @RequestBody GroupSpec spec, @RequestParam(defaultValue = "false") boolean setFilesAside,
                     HttpServletRequest http) {
        return core.groups().update(KIND, name, spec, Web.require(http).permissions(), setFilesAside);
    }

    /** Changes the settings in the body, a JSON Merge Patch, and leaves the others as they are. */
    @PatchMapping("/{name}")
    @RequirePermission(Permissions.GROUPS_WRITE)
    GroupSpec patch(@PathVariable String name, @RequestBody ObjectNode patch, @RequestParam(defaultValue = "false") boolean setFilesAside, HttpServletRequest http) {
        Web.audit(http, "changed", List.copyOf(patch.propertyNames()));
        return core.groups().patch(KIND, name, patch, Web.require(http).permissions(), setFilesAside);
    }

    @DeleteMapping("/{name}")
    @RequirePermission(Permissions.GROUPS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String name, @RequestParam(defaultValue = "false") boolean force) {
        core.groups().delete(KIND, name, force);
    }

    @PostMapping("/{name}/maintenance")
    @RequirePermission(Permissions.GROUPS_WRITE)
    GroupSpec maintenance(@PathVariable String name, @RequestBody(required = false) Toggle toggle) {
        return core.groups().setMaintenance(KIND, name, toggle == null || toggle.enabled() == null || toggle.enabled());
    }

    @PostMapping("/{name}/scale")
    @RequirePermission(Permissions.GROUPS_WRITE)
    GroupSpec scale(@PathVariable String name, @RequestBody Scale scale) {
        return core.groups().setManualCount(KIND, name, scale.count());
    }

    /**
     * Proxies that can take new players, best first. External load balancers and DNS automation use this; it does not
     * influence which backend server a proxy chooses.
     */
    @GetMapping("/{name}/endpoints")
    @RequirePermission(Permissions.INSTANCES_READ)
    List<ProxyEndpoint> endpoints(@PathVariable String name, @RequestParam(required = false) String strategy, @RequestParam(required = false) String region,
                                  @RequestParam(required = false) Double latitude, @RequestParam(required = false) Double longitude) {
        return core.proxies().endpoints(name, strategy, new ClientOrigin(region, latitude, longitude));
    }

    @GetMapping("/{name}/instances")
    @RequirePermission(Permissions.INSTANCES_READ)
    List<InstanceView> instances(@PathVariable String name) {
        var group = core.groups().get(KIND, name);
        return core.view().instances(KIND).stream().filter(i -> i.group().equals(group.name())).toList();
    }
}
