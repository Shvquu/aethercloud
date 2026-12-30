package cloud.aether.controller.api;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.CrashReport;
import cloud.aether.api.model.MetricSeries;
import cloud.aether.api.model.Permissions;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.core.MonitoringService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/monitoring")
class MonitoringController {
    private final ControllerCore core;

    MonitoringController(ControllerCore core) {
        this.core = core;
    }

    /** History of the whole network. */
    @GetMapping("/metrics")
    @RequirePermission(Permissions.MONITORING_READ)
    MetricSeries metrics(@RequestParam(defaultValue = "1h") String range) {
        return core.monitoring().history(MonitoringService.NETWORK, MonitoringService.NETWORK, Ranges.parse(range));
    }

    @GetMapping("/alerts")
    @RequirePermission(Permissions.MONITORING_READ)
    List<AlertView> alerts(@RequestParam(defaultValue = "true") boolean open, @RequestParam(defaultValue = "100") int limit) {
        return open ? core.monitoring().openAlerts() : core.monitoring().recentAlerts(Ranges.limit(limit, 1000));
    }

    @GetMapping("/crashes")
    @RequirePermission(Permissions.INSTANCES_READ)
    List<CrashReport> crashes(@RequestParam(defaultValue = "50") int limit) {
        return core.instanceRepository().findCrashes(null, Ranges.limit(limit, 500));
    }
}
