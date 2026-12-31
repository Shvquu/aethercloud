package cloud.aether.controller.database;

import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.common.minecraft.SoftwareType;

import java.time.Instant;

/**
 * A server or proxy instance.
 *
 * @param persistent whether its node may hold files that must not be lost. Follows the group, but only once the node has confirmed the change
 * @param pinnedRoot the root was chosen by an operator or holds the instance's data
 * @param notBefore  earliest time of the next start attempt; for draining instances the time they are removed even with players
 */
public record Instance(String id, String name, InstanceKind kind, String group, SoftwareType software, String version, String rootId,
                       boolean pinnedRoot, InstanceState state, Desired desired, boolean persistent, boolean maintenance, int port, int memoryMb,
                       int ramLimitMb, double cpuLimit, int diskMb, int crashes, String lastError, Instant notBefore, Instant createdAt,
                       Instant startedAt, Instant stoppedAt, Instant stateSince) {
    /** What the operator or a policy wants the instance to be. */
    public enum Desired {
        RUNNING,
        /** Stop, then start again. */
        RESTARTING,
        /** Takes no new players and is deleted once empty; the group already counts a replacement instead. */
        DRAINING,
        STOPPED,
        DELETED
    }

    /** Whether the instance counts towards the size of its group. */
    public boolean isWanted() {
        return desired == Desired.RUNNING || desired == Desired.RESTARTING;
    }

    public Instance withState(InstanceState newState, Instant now) {
        return new Instance(id, name, kind, group, software, version, rootId, pinnedRoot, newState, desired, persistent, maintenance, port, memoryMb,
            ramLimitMb, cpuLimit, diskMb, crashes, lastError, notBefore, createdAt,
            newState == InstanceState.RUNNING && state != InstanceState.RUNNING && state != InstanceState.LOST ? now : startedAt,
            newState == InstanceState.STOPPED || newState == InstanceState.CRASHED ? now : stoppedAt, newState == state ? stateSince : now);
    }

    public Instance withDesired(Desired value) {
        return new Instance(id, name, kind, group, software, version, rootId, pinnedRoot, state, value, persistent, maintenance, port, memoryMb,
            ramLimitMb, cpuLimit, diskMb, crashes, lastError, notBefore, createdAt, startedAt, stoppedAt, stateSince);
    }

    public Instance withPlacement(String newRootId, int newPort, String newVersion) {
        return new Instance(id, name, kind, group, software, newVersion, newRootId, pinnedRoot || persistent, state, desired, persistent, maintenance,
            newPort, memoryMb, ramLimitMb, cpuLimit, diskMb, crashes, lastError, notBefore, createdAt, startedAt, stoppedAt, stateSince);
    }

    public Instance withPersistence(boolean newPersistent, boolean newPinnedRoot) {
        return new Instance(id, name, kind, group, software, version, rootId, newPinnedRoot, state, desired, newPersistent, maintenance, port, memoryMb,
            ramLimitMb, cpuLimit, diskMb, crashes, lastError, notBefore, createdAt, startedAt, stoppedAt, stateSince);
    }

    public Instance withFailure(int newCrashes, String error, Instant retryAt) {
        return new Instance(id, name, kind, group, software, version, rootId, pinnedRoot, state, desired, persistent, maintenance, port, memoryMb,
            ramLimitMb, cpuLimit, diskMb, newCrashes, error, retryAt, createdAt, startedAt, stoppedAt, stateSince);
    }

    public Instance withLimits(int newMemoryMb, int newRamLimitMb, double newCpuLimit, boolean newMaintenance) {
        return new Instance(id, name, kind, group, software, version, rootId, pinnedRoot, state, desired, persistent, newMaintenance, port,
            newMemoryMb, newRamLimitMb, newCpuLimit, diskMb, crashes, lastError, notBefore, createdAt, startedAt, stoppedAt, stateSince);
    }
}
