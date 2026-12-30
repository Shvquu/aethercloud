package cloud.aether.api.model;

/**
 * Live utilization of a root.
 *
 * @param cpuPercent 0-100 over all cores
 * @param rxBytesPerSecond received network traffic
 */
public record ResourceUsage(double cpuPercent, double loadAverage, long memoryUsedMb, long memoryTotalMb, long diskUsedMb, long diskTotalMb,
                            long rxBytesPerSecond, long txBytesPerSecond, long uptimeSeconds) {
}
