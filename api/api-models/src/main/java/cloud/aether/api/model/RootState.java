package cloud.aether.api.model;

/** Administrative state chosen by operators; independent of connectivity. */
public enum RootState {
    ENABLED,
    /** Keeps running instances but receives no new ones. */
    MAINTENANCE,
    /** Instances are moved away; no new ones are placed. */
    DRAINING,
    DISABLED
}
