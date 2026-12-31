package cloud.aether.controller.api;

import cloud.aether.api.model.Enrollment;
import cloud.aether.api.model.LogLines;
import cloud.aether.api.model.MetricSeries;
import cloud.aether.api.model.NodeView;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RootRequest;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.protocol.message.NodeMessages;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Node agents, one per root. {@code id} accepts a node id, a root id or the name. */
@RestController
@RequestMapping("/api/v1/nodes")
class NodeController {
    private final ControllerCore core;

    NodeController(ControllerCore core) {
        this.core = core;
    }

    @GetMapping
    @RequirePermission(Permissions.ROOTS_READ)
    List<NodeView> list() {
        return core.view().nodes();
    }

    @GetMapping("/{id}")
    @RequirePermission(Permissions.ROOTS_READ)
    NodeView get(@PathVariable String id) {
        return core.view().node(id);
    }

    /** Registers the root the node will run on; the same as {@code POST /roots}. */
    @PostMapping
    @RequirePermission(Permissions.ROOTS_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    Enrollment register(@RequestBody RootRequest request) {
        return core.roots().register(request);
    }

    /** Removes the node together with its root; the same as {@code DELETE /roots/{id}}. */
    @DeleteMapping("/{id}")
    @RequirePermission(Permissions.ROOTS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable String id, @RequestParam(defaultValue = "false") boolean force) {
        core.roots().delete(core.view().node(id).rootId(), force);
    }

    @GetMapping("/{id}/statistics")
    @RequirePermission(Permissions.MONITORING_READ)
    MetricSeries statistics(@PathVariable String id, @RequestParam(defaultValue = "1h") String range) {
        return core.monitoring().history("root", core.view().node(id).rootId(), Ranges.parse(range));
    }

    /** Restarts the agent process. Its servers keep running. */
    @PostMapping("/{id}/restart")
    @RequirePermission(Permissions.ROOTS_WRITE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    void restart(@PathVariable String id) {
        core.nodes().request(core.view().node(id).id(), new NodeMessages.RestartAgent(), Void.class).join();
    }

    @GetMapping("/{id}/logs")
    @RequirePermission(Permissions.ROOTS_WRITE)
    LogLines logs(@PathVariable String id, @RequestParam(defaultValue = "200") int lines) {
        return core.nodes().request(core.view().node(id).id(), new NodeMessages.AgentLogs(Ranges.limit(lines, 5000)), LogLines.class).join();
    }

    @GetMapping("/{id}/processes")
    @RequirePermission(Permissions.ROOTS_READ)
    List<NodeMessages.ManagedProcess> processes(@PathVariable String id) {
        return core.nodes().request(core.view().node(id).id(), new NodeMessages.ListProcesses(), NodeMessages.ProcessList.class).join().processes();
    }
}
