package cloud.aether.controller.core;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceState;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.InstanceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;

/** Measures the load of each group and stores the instance count {@link ScalingPolicy} asks for. */
public final class ScalingEngine {
    private static final Logger LOG = LoggerFactory.getLogger(ScalingEngine.class);

    private final GroupRepository groups;
    private final InstanceRepository instances;
    private final ClusterState state;
    private final Clock clock;

    public ScalingEngine(GroupRepository groups, InstanceRepository instances, ClusterState state, Clock clock) {
        this.groups = groups;
        this.instances = instances;
        this.state = state;
        this.clock = clock;
    }

    public void run() {
        for (var group : groups.findAll()) {
            if (group.scaling().enabled() || group.scaling().manualCount() != null) {
                evaluate(group);
            }
        }
    }

    private void evaluate(GroupSpec group) {
        var wanted = instances.findByGroup(group.name()).stream().filter(Instance::isWanted).toList();
        var running = wanted.stream().filter(i -> i.state() == InstanceState.RUNNING).toList();
        int starting = (int) wanted.stream().filter(i -> i.state().isAlive() && i.state() != InstanceState.RUNNING).count();
        int players = running.stream().mapToInt(i -> state.players(i.id())).sum();
        double cpu = running.stream().mapToDouble(i -> state.stats(i.id()).map(s -> s.cpuPercent() / i.cpuLimit()).orElse(0.0)).average().orElse(0);
        var stored = groups.scaling(group.name()).orElse(new GroupRepository.Scaling(group.minServers(), null));
        var decision = ScalingPolicy.decide(group, new ScalingPolicy.Load(running.size(), starting, players, cpu), stored.target(),
            stored.lastActionAt(), clock.instant());
        if (decision.reason() != null) {
            LOG.info("Scaling {} from {} to {}: {}", group.name(), stored.target(), decision.target(), decision.reason());
            groups.saveScaling(group.name(), new GroupRepository.Scaling(decision.target(), clock.instant()));
        }
    }
}
