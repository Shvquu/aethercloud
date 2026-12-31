package cloud.aether.controller.api;

import cloud.aether.api.model.Finding;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.SystemStatistics;
import cloud.aether.api.model.SystemStatus;
import cloud.aether.api.model.SystemVersion;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.minecraft.Compatibility;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.database.Database;
import cloud.aether.protocol.Protocol;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/system")
class SystemController {
    record Health(String status, boolean leader) {
    }

    private final ControllerCore core;
    private final Leadership leadership;
    private final Database database;
    private final ControllerApplication.ControllerId id;
    private final Metrics metrics;

    SystemController(ControllerCore core, Leadership leadership, Database database, ControllerApplication.ControllerId id, Metrics metrics) {
        this.core = core;
        this.leadership = leadership;
        this.database = database;
        this.id = id;
        this.metrics = metrics;
    }

    /** For load balancers and service managers: 200 from the leader, 503 from a standby, while starting, or without the database. */
    @GetMapping("/health")
    @Access(value = Access.Level.ANYONE, standby = true)
    ResponseEntity<Health> health() {
        boolean healthy = database.isHealthy();
        return ResponseEntity.status(healthy && leadership.isLeading() ? 200 : 503).body(new Health(!healthy ? "DOWN" : leadership.isStarted() ? "UP" : "STARTING", leadership.isLeading()));
    }

    @GetMapping("/status")
    @Access(value = Access.Level.SIGNED_IN, standby = true)
    SystemStatus status() {
        var components = new LinkedHashMap<String, String>();
        boolean databaseUp = database.isHealthy();
        components.put("database", databaseUp ? "UP" : "DOWN");
        var redis = leadership.redisHealthy();
        components.put("redis", redis == null ? "NOT_CONFIGURED" : redis ? "UP" : "DOWN");
        int alerts = 0;
        boolean degraded = !databaseUp || Boolean.FALSE.equals(redis);
        if (databaseUp && leadership.isLeading()) {
            var total = core.view().statistics(core.players().count());
            components.put("nodes", total.nodesOnline() + "/" + total.nodes());
            alerts = core.monitoring().openAlerts().size();
            degraded |= total.nodesOnline() < total.nodes();
        }
        return new SystemStatus(id.name(), leadership.isLeading(), leadership.epoch(), AetherVersion.current(), !databaseUp ? "DOWN" : degraded ? "DEGRADED" : "UP",
            Map.copyOf(components), alerts, leadership.startedAt());
    }

    @GetMapping("/statistics")
    @RequirePermission(Permissions.SYSTEM_READ)
    SystemStatistics statistics() {
        return core.view().statistics(core.players().count());
    }

    @GetMapping("/version")
    @Access(value = Access.Level.SIGNED_IN, standby = true)
    SystemVersion version() {
        return new SystemVersion(AetherVersion.current(), "v1", Protocol.MIN_VERSION, Protocol.MAX_VERSION, Compatibility.RELEASES);
    }

    @GetMapping("/settings")
    @RequirePermission(Permissions.SYSTEM_READ)
    NetworkSettings settings() {
        return core.settings().network();
    }

    @PutMapping("/settings")
    @RequirePermission(Permissions.SYSTEM_WRITE)
    NetworkSettings updateSettings(@RequestBody NetworkSettings settings) {
        return core.settings().updateNetwork(settings);
    }

    /** Examines the installation. This may take a few seconds on large networks. */
    @GetMapping("/diagnostics")
    @RequirePermission(Permissions.SYSTEM_READ)
    List<Finding> diagnostics() {
        return core.diagnostics().run();
    }

    /** Metrics in the Prometheus text format. */
    @GetMapping(path = "/metrics", produces = "text/plain; version=0.0.4; charset=utf-8")
    @RequirePermission(Permissions.MONITORING_READ)
    String prometheus() {
        return metrics.render();
    }
}
