package cloud.aether.api.model;

/** Static facts a node reports about its machine. */
public record HardwareInfo(String os, String arch, String cpuModel, int cpuCores, long memoryMb, long diskMb, String javaVersion) {
}
