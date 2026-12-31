package cloud.aether.api.model;

/** Network-wide totals for the overview. */
public record SystemStatistics(int roots, int rootsOnline, int nodes, int nodesOnline, int servers, int serversRunning, int proxies,
                               int proxiesRunning, int players, int cpuCores, double cpuPercent, long memoryTotalMb, long memoryUsedMb,
                               long memoryAllocatedMb, long memoryAllocatableMb, long diskTotalMb, long diskUsedMb, long rxBytesPerSecond,
                               long txBytesPerSecond) {
}
