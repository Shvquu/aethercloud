package cloud.aether.api.model;

/**
 * @param root  root id or name for manual placement; null lets the scheduler decide
 * @param count number of instances to create
 */
public record CreateInstanceRequest(String group, String root, Integer count, Boolean start) {
}
