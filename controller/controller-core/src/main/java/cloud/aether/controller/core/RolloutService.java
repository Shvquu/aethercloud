package cloud.aether.controller.core;

import cloud.aether.api.model.InstanceState;
import cloud.aether.common.AetherException;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.InstanceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/**
 * Brings a template version to running instances, one at a time. If an instance does not come up again, the rollout stops
 * and the previous version becomes active, so the rest of the network keeps running unchanged.
 */
public final class RolloutService {
    private static final Logger LOG = LoggerFactory.getLogger(RolloutService.class);

    public enum Status {
        RUNNING,
        COMPLETED,
        FAILED,
        /** Failed, and the previous version was activated and the updated instance restarted with it. */
        ROLLED_BACK
    }

    public record Rollout(String template, int version, Status status, List<String> planned, List<String> updated, String error, Instant startedAt,
                          Instant finishedAt) {
    }

    private final TemplateService templates;
    private final GroupRepository groups;
    private final InstanceRepository instances;
    private final InstanceService service;
    private final ExecutorService workers;
    private final Clock clock;
    private final CoreConfig config;
    private final Map<String, Rollout> rollouts = new ConcurrentHashMap<>();

    public RolloutService(TemplateService templates, GroupRepository groups, InstanceRepository instances, InstanceService service,
                          ExecutorService workers, CoreConfig config, Clock clock) {
        this.templates = templates;
        this.groups = groups;
        this.instances = instances;
        this.service = service;
        this.workers = workers;
        this.config = config;
        this.clock = clock;
    }

    public Optional<Rollout> find(String template) {
        return Optional.ofNullable(rollouts.get(template));
    }

    /**
     * @param version           version to activate, or null for the active one
     * @param rollbackOnFailure return to the previously active version when an instance fails
     */
    public Rollout deploy(String template, Integer version, boolean rollbackOnFailure) {
        var before = templates.get(template);
        int target = version != null ? version : before.activeVersion() == null ? 0 : before.activeVersion();
        // When the newest version is active already, the one before it is the fallback.
        int previous = version != null && before.activeVersion() != null && before.activeVersion() != target ? before.activeVersion()
            : before.versions().stream().mapToInt(v -> v.version()).filter(v -> v < target).max().orElse(0);
        var affected = templates.affectedGroups(template);
        var planned = instances.findAll().stream()
            .filter(i -> (affected.contains(i.group()) || i.name().equals(template)) && i.isWanted() && i.state() == InstanceState.RUNNING).toList();
        var rollout = new Rollout(template, target, Status.RUNNING, planned.stream().map(Instance::name).toList(), List.of(), null, clock.instant(), null);
        rollouts.compute(template, (name, current) -> {
            if (current != null && current.status() == Status.RUNNING) {
                throw AetherException.conflict("A rollout of '" + template + "' is already running");
            }
            return rollout;
        });
        if (version != null) {
            try {
                templates.activate(template, version);
            } catch (RuntimeException e) {
                rollouts.remove(template);
                throw e;
            }
        }
        workers.execute(() -> run(rollout, planned, rollbackOnFailure ? previous : 0));
        return rollout;
    }

    private void run(Rollout rollout, List<Instance> planned, int previous) {
        var updated = new ArrayList<String>();
        for (var instance : planned) {
            try {
                update(instance);
                updated.add(instance.name());
                finish(rollout, Status.RUNNING, updated, null);
            } catch (RuntimeException e) {
                var error = instance.name() + ": " + AetherException.describe(e);
                LOG.error("Rollout of {} stopped at {}", rollout.template(), error);
                if (previous > 0) {
                    templates.activate(rollout.template(), previous);
                    instances.find(instance.id()).filter(Instance::isWanted).ifPresent(service::restart);
                }
                finish(rollout, previous > 0 ? Status.ROLLED_BACK : Status.FAILED, updated, error);
                return;
            }
        }
        LOG.info("Rollout of {} version {} updated {} instances", rollout.template(), rollout.version(), updated.size());
        finish(rollout, Status.COMPLETED, updated, null);
    }

    private void finish(Rollout r, Status status, List<String> updated, String error) {
        rollouts.put(r.template(), new Rollout(r.template(), r.version(), status, r.planned(), List.copyOf(updated), error, r.startedAt(),
            status == Status.RUNNING ? null : clock.instant()));
    }

    private void update(Instance instance) {
        var group = groups.find(instance.group()).orElseThrow();
        // Generous, because preparing may include downloads.
        var deadline = Duration.ofSeconds(group.startupTimeoutSeconds() + group.stopTimeoutSeconds() + 300L);
        if (instance.persistent() || !group.autoStart()) {
            var startedBefore = instance.startedAt();
            service.restart(instance);
            await(deadline, () -> {
                var current = instances.find(instance.id()).orElseThrow(() -> AetherException.conflict("was deleted"));
                failIfCrashed(current);
                return current.state() == InstanceState.RUNNING && current.startedAt() != null && !current.startedAt().equals(startedBefore);
            });
            return;
        }
        // Start the replacement first: draining makes the group create one.
        var known = instances.findByGroup(group.name()).stream().map(Instance::id).toList();
        service.drain(instance, Duration.ofSeconds(config.drainTimeoutSeconds()));
        await(deadline, () -> {
            var fresh = instances.findByGroup(group.name()).stream().filter(i -> !known.contains(i.id())).toList();
            fresh.forEach(RolloutService::failIfCrashed);
            return fresh.stream().anyMatch(i -> i.state() == InstanceState.RUNNING);
        });
    }

    private static void failIfCrashed(Instance instance) {
        if (instance.state() == InstanceState.CRASHED) {
            throw AetherException.conflict(instance.name() + " crashed: " + instance.lastError());
        }
    }

    private static void await(Duration timeout, java.util.function.BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw AetherException.conflict("did not become ready in time");
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw AetherException.conflict("the controller is shutting down");
            }
        }
    }
}
