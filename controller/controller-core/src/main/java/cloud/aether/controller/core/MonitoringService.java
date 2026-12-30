package cloud.aether.controller.core;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.AlertView.Severity;
import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceStats;
import cloud.aether.api.model.MetricSeries;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RootState;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Ids;
import cloud.aether.controller.database.AlertRepository;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.MetricsRepository;
import cloud.aether.controller.database.MetricsRepository.Sample;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Records metrics and turns bad conditions into alerts that resolve themselves when the condition ends. */
public final class MonitoringService {
    public static final String NETWORK = "network";
    private static final int[] STEPS = {MetricsRepository.RAW_STEP, 300, 3600};

    private final MetricsRepository metrics;
    private final AlertRepository alerts;
    private final InstanceRepository instances;
    private final ClusterView view;
    private final ClusterState state;
    private final PlayerService players;
    private final EventBus events;
    private final CoreConfig config;
    private final Clock clock;
    /** Since when a threshold has been exceeded; short peaks do not raise alerts. */
    private final Map<String, Instant> exceededSince = new ConcurrentHashMap<>();

    public MonitoringService(MetricsRepository metrics, AlertRepository alerts, InstanceRepository instances, ClusterView view, ClusterState state,
                             PlayerService players, EventBus events, CoreConfig config, Clock clock) {
        this.metrics = metrics;
        this.alerts = alerts;
        this.instances = instances;
        this.view = view;
        this.state = state;
        this.players = players;
        this.events = events;
        this.config = config;
        this.clock = clock;
    }

    // ---- metrics -------------------------------------------------------------------------------------------------

    public void sample() {
        var samples = new ArrayList<Sample>();
        for (var candidate : view.candidates()) {
            var usage = candidate.usage();
            if (candidate.status() == NodeStatus.ONLINE && usage != null) {
                int onRoot = candidate.instances().stream().filter(i -> i.kind() == cloud.aether.api.model.InstanceKind.SERVER)
                    .mapToInt(i -> state.players(i.id())).sum();
                samples.add(new Sample("root", candidate.root().id(), usage.cpuPercent(), (double) usage.memoryUsedMb(), null, (double) usage.diskUsedMb(),
                    (double) usage.rxBytesPerSecond(), (double) usage.txBytesPerSecond(), (double) onRoot, null));
                for (var instance : candidate.instances()) {
                    state.stats(instance.id()).filter(s -> instance.state() == InstanceState.RUNNING).ifPresent(s -> samples.add(new Sample("instance",
                        instance.id(), s.cpuPercent(), (double) s.memoryMb(), (double) s.heapUsedMb(), null, null, null, (double) s.players(), s.tps())));
                }
            }
        }
        var total = view.statistics(players.count());
        samples.add(new Sample(NETWORK, NETWORK, total.cpuPercent(), (double) total.memoryUsedMb(), null, (double) total.diskUsedMb(),
            (double) total.rxBytesPerSecond(), (double) total.txBytesPerSecond(), (double) total.players(), null));
        metrics.insert(clock.instant(), samples);
        events.publish(EventTypes.RESOURCE_USAGE_CHANGED, Permissions.MONITORING_READ, total);
    }

    public void downsample() {
        metrics.downsample(STEPS[0], STEPS[1]);
        metrics.downsample(STEPS[1], STEPS[2]);
    }

    public void applyRetention() {
        metrics.deleteOlderThan(STEPS[0], Duration.ofHours(config.retention().rawMetricsHours()));
        metrics.deleteOlderThan(STEPS[1], Duration.ofDays(Math.min(14, config.retention().metricsDays())));
        metrics.deleteOlderThan(STEPS[2], Duration.ofDays(config.retention().metricsDays()));
        instances.deleteCrashesOlderThan(Duration.ofDays(config.retention().crashDays()));
    }

    /** Chooses the finest resolution that covers the range with a reasonable number of points. */
    public MetricSeries history(String subjectType, String subjectId, Duration range) {
        if (range.isNegative() || range.isZero() || range.toDays() > 400) {
            throw AetherException.invalid("range must be between 1 minute and 400 days");
        }
        int step = range.toHours() <= Math.min(3, config.retention().rawMetricsHours()) ? STEPS[0] : range.toHours() <= 72 ? STEPS[1] : STEPS[2];
        var now = clock.instant();
        return metrics.query(subjectType, subjectId, step, now.minus(range), now);
    }

    // ---- alerts --------------------------------------------------------------------------------------------------

    public List<AlertView> openAlerts() {
        return alerts.findOpen();
    }

    public List<AlertView> recentAlerts(int limit) {
        return alerts.findRecent(limit);
    }

    public void open(String rule, Severity severity, String subjectType, String subjectId, String subjectName, String message) {
        var alert = new AlertView(Ids.next("alert"), rule, severity, subjectType, subjectId, subjectName, message, clock.instant(), null);
        if (alerts.open(alert)) {
            events.publish(EventTypes.ALERT_OPENED, Permissions.MONITORING_READ, alert);
        }
    }

    public void resolve(String rule, String subjectId) {
        alerts.resolve(rule, subjectId).ifPresent(a -> events.publish(EventTypes.ALERT_RESOLVED, Permissions.MONITORING_READ, a));
    }

    private void condition(boolean active, String rule, Severity severity, String subjectType, String subjectId, String subjectName, String message) {
        if (active) {
            open(rule, severity, subjectType, subjectId, subjectName, message);
        } else {
            resolve(rule, subjectId);
        }
    }

    private boolean lasting(String key, boolean exceeded, Duration duration) {
        if (!exceeded) {
            exceededSince.remove(key);
            return false;
        }
        var since = exceededSince.computeIfAbsent(key, k -> clock.instant());
        return !since.plus(duration).isAfter(clock.instant());
    }

    /** Evaluates all rules. Only open alerts are touched on the way out, so quiet networks cause no writes. */
    public void evaluate() {
        var open = new HashSet<String>();
        openAlerts().forEach(a -> open.add(a.rule() + "|" + a.subjectId()));
        var known = new HashSet<String>();
        for (var c : view.candidates()) {
            var root = c.root();
            known.add(root.id());
            check(open, c.status() == NodeStatus.UNREACHABLE && root.state() != RootState.DISABLED, "root-unreachable", Severity.CRITICAL, "root", root.id(),
                root.name(), "The node agent does not respond; " + c.instances().size() + " instances are affected");
            var usage = c.status() == NodeStatus.ONLINE ? c.usage() : null;
            var sustained = Duration.ofMinutes(2);
            check(open, usage != null && lasting("mem|" + root.id(), usage.memoryUsedMb() > usage.memoryTotalMb() * 0.95, sustained), "root-memory",
                Severity.WARNING, "root", root.id(), root.name(), "More than 95% of the memory is in use");
            check(open, usage != null && lasting("cpu|" + root.id(), usage.cpuPercent() > 95, sustained), "root-cpu", Severity.WARNING, "root", root.id(),
                root.name(), "CPU usage has been above 95% for two minutes");
            check(open, usage != null && usage.diskUsedMb() > usage.diskTotalMb() * 0.9, "root-disk", Severity.WARNING, "root", root.id(), root.name(),
                "More than 90% of the disk is in use");
        }
        for (var i : instances.findAll()) {
            known.add(i.id());
            evaluate(open, i);
        }
        // Subjects that no longer exist cannot recover, so their alerts end with them.
        openAlerts().stream().filter(a -> a.subjectType().equals("root") || a.subjectType().equals("instance"))
            .filter(a -> !known.contains(a.subjectId())).forEach(a -> resolve(a.rule(), a.subjectId()));
    }

    private void evaluate(HashSet<String> open, Instance i) {
        var now = clock.instant();
        check(open, i.isWanted() && i.state() == InstanceState.CRASHED && i.notBefore() == null, "instance-failed", Severity.CRITICAL, "instance", i.id(),
            i.name(), String.valueOf(i.lastError()));
        check(open, i.isWanted() && i.state() == InstanceState.PENDING && i.stateSince().plusSeconds(60).isBefore(now), "instance-pending", Severity.WARNING,
            "instance", i.id(), i.name(), i.lastError() == null ? "Waiting for a root" : i.lastError());
        var stats = i.state() == InstanceState.RUNNING ? state.stats(i.id()).orElse(null) : null;
        check(open, stats != null && lasting("tps|" + i.id(), stats.tps() != null && stats.tps() < 15, Duration.ofMinutes(1)), "instance-tps",
            Severity.WARNING, "instance", i.id(), i.name(), "The server has run below 15 TPS for a minute");
        check(open, stats != null && lasting("heap|" + i.id(), heapIsFull(stats), Duration.ofMinutes(3)), "instance-memory", Severity.WARNING, "instance",
            i.id(), i.name(), "More than 95% of the heap has been in use for three minutes");
    }

    private static boolean heapIsFull(InstanceStats stats) {
        return stats.heapMaxMb() > 0 && stats.heapUsedMb() > stats.heapMaxMb() * 0.95;
    }

    private void check(HashSet<String> open, boolean active, String rule, Severity severity, String type, String id, String name, String message) {
        if (active != open.contains(rule + "|" + id)) {
            condition(active, rule, severity, type, id, name, message);
        }
    }
}
