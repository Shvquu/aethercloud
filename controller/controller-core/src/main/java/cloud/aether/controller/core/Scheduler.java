package cloud.aether.controller.core;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.ResourceUsage;
import cloud.aether.api.model.RootState;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.Root;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleBiFunction;

/**
 * Chooses the root for an instance: first every hard requirement is checked, then the remaining roots are scored.
 * The computation has no side effects, so the same input always gives the same answer.
 */
public final class Scheduler {
    /** What an instance needs from its root. */
    public record Needs(int ramMb, double cpu, int diskMb) {
    }

    /**
     * A root with its current load.
     *
     * @param usage     last measured utilization, or null when none has arrived yet
     * @param instances instances assigned to the root that occupy resources
     */
    public record Candidate(Root root, NodeStatus status, ResourceUsage usage, List<Instance> instances) {
        public long allocatedMemoryMb() {
            return instances.stream().mapToLong(Instance::ramLimitMb).sum();
        }

        public double allocatedCpu() {
            return instances.stream().mapToDouble(Instance::cpuLimit).sum();
        }

        public long allocatedDiskMb() {
            return instances.stream().mapToLong(Instance::diskMb).sum();
        }

        /** Memory the scheduler may hand out in total. */
        public long allocatableMemoryMb() {
            var hardware = root.hardware();
            return hardware == null ? 0 : Math.max(0, (long) ((hardware.memoryMb() - root.limits().reservedMemoryMb()) * root.limits().memoryOvercommit()));
        }

        public double allocatableCpu() {
            return root.hardware() == null ? 0 : root.hardware().cpuCores() * root.limits().cpuOvercommit();
        }
    }

    /**
     * @param root     chosen root, or null when none fits
     * @param rejected one line per unsuitable root for operators
     */
    public record Decision(Root root, List<String> rejected) {
        public String explain() {
            return rejected.isEmpty() ? "No roots are registered" : "No root fits: " + String.join("; ", rejected);
        }
    }

    private final List<ToDoubleBiFunction<GroupSpec, Root>> scorers;

    public Scheduler() {
        this(List.of());
    }

    /** @param scorers additional preferences from modules; each returns a value between 0 and 1 */
    public Scheduler(List<ToDoubleBiFunction<GroupSpec, Root>> scorers) {
        this.scorers = scorers;
    }

    /**
     * @param onlyRoot restricts the choice to this root id (manual placement or existing data), or null
     */
    public Decision place(GroupSpec group, Needs needs, List<Candidate> candidates, String onlyRoot) {
        var rejected = new ArrayList<String>();
        Candidate best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        long fewestPeers = Long.MAX_VALUE;
        // Several proxies exist so that one root can fail. The load of a moment must not put them on the same one.
        boolean peersFirst = group.type().isProxy() && group.placement().spread();
        for (var candidate : candidates) {
            if (onlyRoot != null && !candidate.root().id().equals(onlyRoot)) {
                continue;
            }
            var problem = problem(group, needs, candidate, onlyRoot != null);
            if (problem != null) {
                rejected.add(candidate.root().name() + ": " + problem);
                continue;
            }
            double score = score(group, needs, candidate);
            long peers = peersFirst ? peers(group, candidate) : 0;
            if (peers < fewestPeers || peers == fewestPeers && score > bestScore) {
                best = candidate;
                bestScore = score;
                fewestPeers = peers;
            }
        }
        return new Decision(best == null ? null : best.root(), rejected);
    }

    private static String problem(GroupSpec group, Needs needs, Candidate c, boolean manual) {
        var root = c.root();
        if (c.status() != NodeStatus.ONLINE) {
            return "node is " + c.status().name().toLowerCase(java.util.Locale.ROOT);
        }
        if (root.state() != RootState.ENABLED) {
            return "root is in state " + root.state().name().toLowerCase(java.util.Locale.ROOT);
        }
        if (root.hardware() == null) {
            return "hardware is unknown";
        }
        if (!manual) {
            var restriction = restriction(group, root);
            if (restriction != null) {
                return restriction;
            }
        }
        if (c.instances().size() >= root.limits().maxInstances()) {
            return "limit of " + root.limits().maxInstances() + " instances reached";
        }
        long freeMemory = c.allocatableMemoryMb() - c.allocatedMemoryMb();
        if (freeMemory < needs.ramMb()) {
            return "needs " + needs.ramMb() + " MiB RAM, " + Math.max(0, freeMemory) + " MiB free";
        }
        double freeCpu = c.allocatableCpu() - c.allocatedCpu();
        if (freeCpu + 1e-9 < needs.cpu()) {
            return "needs " + needs.cpu() + " CPU, " + Math.max(0, Math.round(freeCpu * 10) / 10.0) + " free";
        }
        if (c.usage() != null && c.usage().diskTotalMb() - c.usage().diskUsedMb() < needs.diskMb()) {
            return "not enough free disk space";
        }
        return null;
    }

    private static String restriction(GroupSpec group, Root root) {
        var placement = group.placement();
        if (!placement.roots().isEmpty() && !matches(placement.roots(), root)) {
            return "not among the group's roots";
        }
        if (matches(placement.excludeRoots(), root)) {
            return "excluded by the group";
        }
        if (!placement.rootGroups().isEmpty() && placement.rootGroups().stream().noneMatch(root.groups()::contains)) {
            return "not in root group " + String.join("/", placement.rootGroups());
        }
        if (!placement.regions().isEmpty() && (root.region() == null || placement.regions().stream().noneMatch(root.region()::equalsIgnoreCase))) {
            return "not in region " + String.join("/", placement.regions());
        }
        if (!root.tags().containsAll(placement.tags())) {
            return "lacks required tags";
        }
        return null;
    }

    private static boolean matches(List<String> references, Root root) {
        return references.stream().anyMatch(r -> r.equals(root.id()) || r.equalsIgnoreCase(root.name()));
    }

    private static long peers(GroupSpec group, Candidate c) {
        return c.instances().stream().filter(i -> i.group().equals(group.name())).count();
    }

    private double score(GroupSpec group, Needs needs, Candidate c) {
        double memory = 1 - (double) (c.allocatedMemoryMb() + needs.ramMb()) / c.allocatableMemoryMb();
        double cpuAllocation = 1 - (c.allocatedCpu() + needs.cpu()) / c.allocatableCpu();
        var usage = c.usage();
        double cpuIdle = usage == null ? 0.5 : 1 - usage.cpuPercent() / 100;
        double disk = usage == null || usage.diskTotalMb() == 0 ? 0.5 : 1 - (double) usage.diskUsedMb() / usage.diskTotalMb();
        // 1 Gbit/s of traffic counts as a busy network.
        double network = usage == null ? 0.5 : 1 - Math.min(1, (usage.rxBytesPerSecond() + usage.txBytesPerSecond()) / 125_000_000.0);
        double score = 0.35 * memory + 0.15 * cpuAllocation + 0.2 * cpuIdle + 0.05 * disk + 0.05 * network;
        if (group.placement().spread()) {
            score += 0.4 / (1 + peers(group, c));
        }
        // Ten points of administrator priority outweigh a completely idle root.
        score += c.root().priority() * 0.12;
        for (var scorer : scorers) {
            score += 0.2 * Math.clamp(scorer.applyAsDouble(group, c.root()), 0, 1);
        }
        return score;
    }
}
