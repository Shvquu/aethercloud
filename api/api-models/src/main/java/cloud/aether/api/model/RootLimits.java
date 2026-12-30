package cloud.aether.api.model;

import cloud.aether.common.config.Validatable;

import java.util.function.Consumer;

/**
 * Scheduling limits of a root.
 *
 * @param reservedMemoryMb  kept free for the operating system and the agent
 * @param memoryOvercommit  1.0 never allocates more than physical memory; higher values must be chosen deliberately
 * @param cpuOvercommit     CPU is compressible, so sharing cores is the default
 */
public record RootLimits(int reservedMemoryMb, double memoryOvercommit, double cpuOvercommit, int maxInstances, int portStart, int portEnd)
    implements Validatable {
    public RootLimits {
        reservedMemoryMb = reservedMemoryMb == 0 ? 1024 : reservedMemoryMb;
        memoryOvercommit = memoryOvercommit == 0 ? 1.0 : memoryOvercommit;
        cpuOvercommit = cpuOvercommit == 0 ? 4.0 : cpuOvercommit;
        maxInstances = maxInstances == 0 ? 200 : maxInstances;
        portStart = portStart == 0 ? 30000 : portStart;
        portEnd = portEnd == 0 ? 30999 : portEnd;
    }

    public static RootLimits defaults() {
        return new RootLimits(0, 0, 0, 0, 0, 0);
    }

    @Override
    public void validate(Consumer<String> problems) {
        if (reservedMemoryMb < 0) {
            problems.accept("limits.reservedMemoryMb must not be negative");
        }
        if (memoryOvercommit < 0.1 || memoryOvercommit > 4 || cpuOvercommit < 0.1 || cpuOvercommit > 64) {
            problems.accept("limits.memoryOvercommit must be within 0.1-4 and cpuOvercommit within 0.1-64");
        }
        if (maxInstances < 1) {
            problems.accept("limits.maxInstances must be positive");
        }
        if (portStart < 1024 || portEnd > 65535 || portEnd < portStart) {
            problems.accept("limits.portStart/portEnd must be a range within 1024-65535");
        }
    }
}
