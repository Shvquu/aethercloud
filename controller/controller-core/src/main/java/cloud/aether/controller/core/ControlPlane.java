package cloud.aether.controller.core;

import cloud.aether.api.model.NodeStatus;
import cloud.aether.common.util.Threads;
import cloud.aether.controller.database.AuditRepository;
import cloud.aether.controller.database.PlayerRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.controller.security.AccountService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs the periodic work of the leading controller. */
public final class ControlPlane implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ControlPlane.class);

    private final ClusterState state;
    private final RootRepository roots;
    private final InstanceService instances;
    private final Reconciler reconciler;
    private final ScalingEngine scaling;
    private final BackendDirectory backends;
    private final PlayerService players;
    private final MonitoringService monitoring;
    private final BackupService backups;
    private final AccountService accounts;
    private final AuditRepository audit;
    private final PlayerRepository playerRepository;
    private final CoreConfig config;
    private final ExecutorService workers;
    private final ScheduledExecutorService timer = Threads.scheduler("aether-control");
    private final List<AutoCloseable> tasks = new ArrayList<>();
    private final Map<String, NodeStatus> lastStatus = new ConcurrentHashMap<>();
    private final AtomicBoolean reconcileQueued = new AtomicBoolean();
    private volatile boolean running;

    public ControlPlane(ClusterState state, RootRepository roots, InstanceService instances, Reconciler reconciler, ScalingEngine scaling,
                        BackendDirectory backends, PlayerService players, MonitoringService monitoring, BackupService backups, AccountService accounts,
                        AuditRepository audit, PlayerRepository playerRepository, CoreConfig config, ExecutorService workers) {
        this.state = state;
        this.roots = roots;
        this.instances = instances;
        this.reconciler = reconciler;
        this.scaling = scaling;
        this.backends = backends;
        this.players = players;
        this.monitoring = monitoring;
        this.backups = backups;
        this.accounts = accounts;
        this.audit = audit;
        this.playerRepository = playerRepository;
        this.config = config;
        this.workers = workers;
    }

    /** Called once this controller has become the leader. */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        state.reset();
        players.load();
        instances.onChange(this::reconcileSoon);
        repeat("connectivity", Duration.ofSeconds(1), this::checkConnectivity);
        repeat("reconcile", Duration.ofSeconds(1), reconciler::run);
        repeat("backends", Duration.ofMillis(500), backends::run);
        repeat("scaling", Duration.ofSeconds(5), scaling::run);
        repeat("players", Duration.ofSeconds(5), players::removeOrphans);
        repeat("alerts", Duration.ofSeconds(10), monitoring::evaluate);
        repeat("heartbeats", Duration.ofSeconds(10), () -> roots.touchHeartbeats(state.connectedNodes()));
        repeat("metrics", Duration.ofSeconds(15), monitoring::sample);
        repeat("downsampling", Duration.ofMinutes(5), monitoring::downsample);
        repeat("backups", Duration.ofSeconds(30), backups::run);
        repeat("housekeeping", Duration.ofHours(1), this::housekeeping);
        LOG.info("Control plane started");
    }

    private void repeat(String name, Duration delay, Runnable task) {
        tasks.add(Threads.repeat(timer, workers, name, delay, task));
    }

    /** Several changes in quick succession lead to one extra pass. */
    private void reconcileSoon() {
        if (running && reconcileQueued.compareAndSet(false, true)) {
            workers.execute(() -> {
                try {
                    reconciler.run(() -> reconcileQueued.set(false));
                } catch (RuntimeException e) {
                    LOG.error("Reconciling failed; the next pass tries again", e);
                }
            });
        }
    }

    private void checkConnectivity() {
        for (Root root : roots.findAll()) {
            var status = state.status(root);
            var previous = lastStatus.put(root.id(), status);
            if (status == NodeStatus.UNREACHABLE) {
                if (previous != NodeStatus.UNREACHABLE) {
                    LOG.error("Root {} is unreachable", root.name());
                }
                instances.onRootLost(root);
            }
        }
    }

    private void housekeeping() {
        monitoring.applyRetention();
        accounts.deleteExpiredSessions();
        audit.deleteOlderThan(Duration.ofDays(config.retention().auditDays()));
        playerRepository.deleteOlderThan(Duration.ofDays(config.retention().playerDays()));
    }

    @Override
    public synchronized void close() {
        running = false;
        timer.shutdownNow();
        tasks.forEach(t -> {
            try {
                t.close();
            } catch (Exception e) {
                LOG.debug("Cancelling a task failed", e);
            }
        });
        tasks.clear();
    }
}
