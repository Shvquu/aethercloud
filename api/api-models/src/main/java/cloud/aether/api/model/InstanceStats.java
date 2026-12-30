package cloud.aether.api.model;

/**
 * Live measurements of an instance. {@code tps} and {@code mspt} are null for proxies.
 *
 * @param cpuPercent 100 equals one full core
 */
public record InstanceStats(String instanceId, double cpuPercent, long memoryMb, long heapUsedMb, long heapMaxMb, int players, int maxPlayers,
                            Double tps, Double mspt, long uptimeSeconds) {
}
