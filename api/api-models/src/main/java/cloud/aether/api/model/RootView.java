package cloud.aether.api.model;

import java.time.Instant;
import java.util.List;

/** A root server with its live utilization and allocation. */
public record RootView(String id, String name, String description, String hostname, String publicAddress, String privateAddress,
                       String network, String region, Double latitude, Double longitude, List<String> tags, List<String> groups,
                       int priority, RootState state, NodeStatus status, String nodeId, HardwareInfo hardware, ResourceUsage usage,
                       Allocation allocation, RootLimits limits, Instant lastHeartbeat, Instant createdAt) {

    /**
     * @param allocatableMemoryMb memory the scheduler may hand out after reserve and overcommit
     */
    public record Allocation(int servers, int proxies, long allocatedMemoryMb, long allocatableMemoryMb, double allocatedCpu,
                             double allocatableCpu, long allocatedDiskMb) {
    }
}
