package cloud.aether.api.model;

/** Changes that apply with the next start of a persistent instance, except maintenance, which applies immediately. */
public record UpdateInstanceRequest(Integer memoryMb, Integer ramLimitMb, Double cpuLimit, Boolean maintenance) {
}
