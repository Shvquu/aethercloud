package cloud.aether.controller.api;

import cloud.aether.api.model.Enrollment;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.MetricSeries;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RootGroup;
import cloud.aether.api.model.RootRequest;
import cloud.aether.api.model.RootState;
import cloud.aether.api.model.RootView;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Ids;
import cloud.aether.controller.core.ControllerCore;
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

import java.util.List;

/** Root servers. {@code id} accepts an id or a name everywhere. */
@RestController
@RequestMapping("/api/v1")
class RootController {
    record Toggle(Boolean enabled) {
        boolean value() {
            return enabled == null || enabled;
        }
    }

    record RootGroupRequest(String description) {
    }

    private final ControllerCore core;

    RootController(ControllerCore core) {
        this.core = core;
    }

    @GetMapping("/roots")
    @RequirePermission(Permissions.ROOTS_READ)
    List<RootView> list(@RequestParam(required = false) String group, @RequestParam(required = false) String region, @RequestParam(required = false) String tag) {
        return core.view().roots().stream()
            .filter(r -> group == null || r.groups().contains(group))
            .filter(r -> region == null || region.equalsIgnoreCase(r.region()))
            .filter(r -> tag == null || r.tags().contains(tag)).toList();
    }

    /** Registers a root and returns the command that installs its node agent. The token is shown only once. */
    @PostMapping("/roots")
    @RequirePermission(Permissions.ROOTS_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    Enrollment register(@RequestBody RootRequest request) {
        return core.roots().register(request);
    }

    @GetMapping("/roots/{id}")
    @RequirePermission(Permissions.ROOTS_READ)
    RootView get(@PathVariable String id) {
        return core.view().root(id);
    }

    @PatchMapping("/roots/{id}")
    @RequirePermission(Permissions.ROOTS_WRITE)
    RootView update(@PathVariable String id, @RequestBody RootRequest request) {
        return core.view().root(core.roots().update(id, request).id());
    }

    @DeleteMapping("/roots/{id}")
    @RequirePermission(Permissions.ROOTS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String id, @RequestParam(defaultValue = "false") boolean force) {
        core.roots().delete(id, force);
    }

    /** Issues a new enrollment token, for a reinstalled machine. */
    @PostMapping("/roots/{id}/enrollment")
    @RequirePermission(Permissions.ROOTS_WRITE)
    Enrollment enrollment(@PathVariable String id) {
        return core.roots().renewEnrollment(id);
    }

    /** No new instances are placed on the root; running ones stay. */
    @PostMapping("/roots/{id}/maintenance")
    @RequirePermission(Permissions.ROOTS_WRITE)
    RootView maintenance(@PathVariable String id, @RequestBody(required = false) Toggle toggle) {
        return state(id, toggle, RootState.MAINTENANCE);
    }

    /** Moves dynamic instances to other roots. */
    @PostMapping("/roots/{id}/drain")
    @RequirePermission(Permissions.ROOTS_WRITE)
    RootView drain(@PathVariable String id, @RequestBody(required = false) Toggle toggle) {
        return state(id, toggle, RootState.DRAINING);
    }

    @PostMapping("/roots/{id}/disable")
    @RequirePermission(Permissions.ROOTS_WRITE)
    RootView disable(@PathVariable String id) {
        return state(id, null, RootState.DISABLED);
    }

    @PostMapping("/roots/{id}/enable")
    @RequirePermission(Permissions.ROOTS_WRITE)
    RootView enable(@PathVariable String id) {
        return state(id, null, RootState.ENABLED);
    }

    private RootView state(String id, Toggle toggle, RootState state) {
        return core.view().root(core.roots().setState(id, toggle == null || toggle.value() ? state : RootState.ENABLED).id());
    }

    @GetMapping("/roots/{id}/statistics")
    @RequirePermission(Permissions.MONITORING_READ)
    MetricSeries statistics(@PathVariable String id, @RequestParam(defaultValue = "1h") String range) {
        return core.monitoring().history("root", core.view().requireRoot(id).id(), Ranges.parse(range));
    }

    @GetMapping("/roots/{id}/instances")
    @RequirePermission(Permissions.INSTANCES_READ)
    List<InstanceView> instances(@PathVariable String id) {
        return core.view().instancesOf(core.view().requireRoot(id));
    }

    @GetMapping("/root-groups")
    @RequirePermission(Permissions.ROOTS_READ)
    List<RootGroup> groups() {
        return core.rootRepository().findGroups();
    }

    @PutMapping("/root-groups/{name}")
    @RequirePermission(Permissions.ROOTS_WRITE)
    RootGroup saveGroup(@PathVariable String name, @RequestBody(required = false) RootGroupRequest request) {
        core.rootRepository().saveGroup(Ids.requireName("Root group name", name), request == null ? null : request.description());
        return core.rootRepository().findGroups().stream().filter(g -> g.name().equals(name)).findFirst().orElseThrow();
    }

    @DeleteMapping("/root-groups/{name}")
    @RequirePermission(Permissions.ROOTS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteGroup(@PathVariable String name) {
        if (!core.rootRepository().deleteGroup(name)) {
            throw AetherException.notFound("Root group", name);
        }
    }
}
