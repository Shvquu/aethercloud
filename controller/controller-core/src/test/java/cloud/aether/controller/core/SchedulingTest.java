package cloud.aether.controller.core;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.ResourceUsage;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootState;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.Root;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulingTest {
    private static final Instant NOW = Instant.EPOCH.plusSeconds(1_000_000);
    private static final Scheduler.Needs NEEDS = new Scheduler.Needs(4096, 2, 1024);
    private final Scheduler scheduler = new Scheduler();

    private static GroupSpec group(String extra) {
        return Json.read("{\"name\":\"Lobby\",\"minecraftVersion\":\"26.3\"" + (extra.isEmpty() ? "" : "," + extra) + "}", GroupSpec.class);
    }

    private static Root root(String name, long memoryMb, String region, int priority, RootState state, RootLimits limits) {
        return new Root("root_" + name, name, null, name, null, null, null, region, null, null, List.of(), List.of(region.toUpperCase()), priority, state,
            limits, new HardwareInfo("Linux", "amd64", "cpu", 16, memoryMb, 500_000, "25"), NOW, new Root.Node("node_" + name, "key", null, 1, NOW, NOW));
    }

    private static Scheduler.Candidate candidate(Root root, int instances, double cpu) {
        var list = new ArrayList<Instance>();
        for (int i = 0; i < instances; i++) {
            list.add(new Instance(root.id() + i, "Lobby-" + i, InstanceKind.SERVER, "Lobby", SoftwareType.PAPER, "26.3", root.id(), false,
                InstanceState.RUNNING, Instance.Desired.RUNNING, false, false, 1, 3500, 4096, 2, 1024, 0, null, null, NOW, NOW, null, NOW));
        }
        return new Scheduler.Candidate(root, NodeStatus.ONLINE, new ResourceUsage(cpu, 0, 0, root.hardware().memoryMb(), 0, 500_000, 0, 0, 1), list);
    }

    private static Scheduler.Candidate candidate(String name, int instances, double cpu) {
        return candidate(root(name, 65_536, "eu", 0, RootState.ENABLED, RootLimits.defaults()), instances, cpu);
    }

    @Test
    void spreadsInstancesOverRoots() {
        var counts = new HashMap<String, Integer>(java.util.Map.of("a", 0, "b", 0, "c", 0));
        for (int i = 0; i < 9; i++) {
            var candidates = counts.entrySet().stream().map(e -> candidate(e.getKey(), e.getValue(), 10)).toList();
            counts.merge(scheduler.place(group(""), NEEDS, candidates, null).root().name(), 1, Integer::sum);
        }
        assertThat(counts).containsOnly(java.util.Map.entry("a", 3), java.util.Map.entry("b", 3), java.util.Map.entry("c", 3));
    }

    @Test
    void keepsProxiesApartEvenOnBusyRoots() {
        var free = root("free", 65_536, "eu", 0, RootState.ENABLED, RootLimits.defaults());
        var used = root("used", 65_536, "eu", 10, RootState.ENABLED, RootLimits.defaults());
        // The root without a proxy is busy for a moment, the other one is idle and preferred by the administrator.
        var candidates = List.of(candidate(used, 1, 0), candidate(free, 0, 100));
        assertThat(scheduler.place(group("\"type\":\"VELOCITY\""), NEEDS, candidates, null).root()).isEqualTo(free);
        assertThat(scheduler.place(group("\"type\":\"VELOCITY\",\"placement\":{\"spread\":false}"), NEEDS, candidates, null).root()).isEqualTo(used);
        assertThat(scheduler.place(group(""), NEEDS, candidates, null).root()).isEqualTo(used);
        // One root is still better than no proxy.
        assertThat(scheduler.place(group("\"type\":\"VELOCITY\""), NEEDS, List.of(candidate(used, 1, 0)), null).root()).isEqualTo(used);
    }

    @Test
    void neverOvercommitsMemoryUnlessConfigured() {
        // 9216 MiB - 1024 reserved = 8192 MiB: exactly two instances.
        var small = root("a", 9216, "eu", 0, RootState.ENABLED, RootLimits.defaults());
        assertThat(scheduler.place(group(""), NEEDS, List.of(candidate(small, 1, 0)), null).root()).isNotNull();
        var full = scheduler.place(group(""), NEEDS, List.of(candidate(small, 2, 0)), null);
        assertThat(full.root()).isNull();
        assertThat(full.explain()).contains("needs 4096 MiB RAM, 0 MiB free");
        var generous = root("a", 9216, "eu", 0, RootState.ENABLED, new RootLimits(0, 2.0, 0, 0, 0, 0));
        assertThat(scheduler.place(group(""), NEEDS, List.of(candidate(generous, 2, 0)), null).root()).isNotNull();
    }

    @Test
    void honoursRestrictionsStateAndPriority() {
        var us = root("us", 65_536, "us", 0, RootState.ENABLED, RootLimits.defaults());
        var maintenance = root("m", 65_536, "eu", 0, RootState.MAINTENANCE, RootLimits.defaults());
        var offline = new Scheduler.Candidate(root("o", 65_536, "eu", 0, RootState.ENABLED, RootLimits.defaults()), NodeStatus.DEGRADED, null, List.of());
        var all = List.of(candidate(us, 0, 0), candidate(maintenance, 0, 0), offline);
        var decision = scheduler.place(group("\"placement\":{\"regions\":[\"EU\"]}"), NEEDS, all, null);
        assertThat(decision.root()).isNull();
        assertThat(decision.rejected()).hasSize(3);
        assertThat(scheduler.place(group("\"placement\":{\"rootGroups\":[\"US\"]}"), NEEDS, all, null).root()).isEqualTo(us);
        assertThat(scheduler.place(group("\"placement\":{\"excludeRoots\":[\"US\"]}"), NEEDS, all, null).root()).isNull();
        // Manual placement ignores the group's restrictions but not capacity or health.
        assertThat(scheduler.place(group("\"placement\":{\"regions\":[\"EU\"]}"), NEEDS, all, us.id()).root()).isEqualTo(us);
        assertThat(scheduler.place(group(""), NEEDS, all, maintenance.id()).root()).isNull();

        var preferred = root("p", 65_536, "eu", 10, RootState.ENABLED, RootLimits.defaults());
        assertThat(scheduler.place(group(""), NEEDS, List.of(candidate("a", 0, 0), candidate(preferred, 5, 80)), null).root()).isEqualTo(preferred);
        assertThat(scheduler.place(group(""), NEEDS, List.of(candidate("busy", 0, 95), candidate("idle", 0, 5)), null).root().name()).isEqualTo("idle");
    }

    private static final String SCALING = "\"minServers\":1,\"maxServers\":5,\"scaling\":{\"enabled\":true,\"maxPlayers\":100,\"scaleUpThreshold\":80,"
        + "\"scaleDownThreshold\":20,\"cooldownSeconds\":60}";

    private static int target(GroupSpec group, int running, int starting, int players, int current, long secondsSinceAction) {
        return ScalingPolicy.decide(group, new ScalingPolicy.Load(running, starting, players, 0), current, NOW.minusSeconds(secondsSinceAction), NOW).target();
    }

    @Test
    void scalesWithPlayersWithinLimits() {
        var group = group(SCALING);
        assertThat(target(group, 1, 0, 79, 1, 999)).isEqualTo(1);
        assertThat(target(group, 1, 0, 80, 1, 999)).isEqualTo(2);
        assertThat(target(group, 1, 0, 100, 1, 10)).as("cooldown").isEqualTo(1);
        assertThat(target(group, 1, 1, 100, 1, 999)).as("one is already starting").isEqualTo(1);
        assertThat(target(group, 2, 0, 200, 2, 999)).isEqualTo(3);
        assertThat(target(group, 5, 0, 500, 5, 999)).as("maximum").isEqualTo(5);
        assertThat(target(group, 3, 0, 50, 3, 999)).isEqualTo(2);
        assertThat(target(group, 1, 0, 0, 1, 999)).as("minimum").isEqualTo(1);
    }

    @Test
    void doesNotFlapBetweenSizes() {
        var group = group(SCALING);
        for (int players = 0; players <= 500; players++) {
            for (int size = 1; size <= 5; size++) {
                int next = target(group, size, 0, players, size, 999);
                if (next < size) {
                    assertThat(target(group, next, 0, players, next, 999)).as("%d players, %d servers", players, size).isLessThanOrEqualTo(next);
                }
            }
        }
    }

    @Test
    void manualCountOverridesEverything() {
        assertThat(target(group("\"maxServers\":5,\"scaling\":{\"enabled\":true,\"manualCount\":4}"), 1, 0, 0, 1, 0)).isEqualTo(4);
        assertThat(target(group("\"minServers\":2"), 5, 0, 500, 5, 999)).as("disabled").isEqualTo(2);
    }
}
