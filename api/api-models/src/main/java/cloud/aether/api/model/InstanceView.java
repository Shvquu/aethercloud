package cloud.aether.api.model;

import cloud.aether.common.minecraft.SoftwareType;

import java.time.Instant;

/** A server or proxy instance. */
public record InstanceView(String id, String name, InstanceKind kind, String group, SoftwareType software, String minecraftVersion,
                           String rootId, String rootName, InstanceState state, InstanceState desiredState, boolean persistent,
                           boolean maintenance, String address, int port, int memoryMb, int ramLimitMb, double cpuLimit, InstanceStats stats,
                           String lastError, int crashes, Instant createdAt, Instant startedAt, Instant stoppedAt) {
}
