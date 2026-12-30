package cloud.aether.api.model;

/** Lifecycle of a server or proxy instance. */
public enum InstanceState {
    /** Waiting for a root with enough capacity. */
    PENDING,
    /** The node is downloading software and deploying templates. */
    PREPARING,
    /** The process runs but has not reported readiness. */
    STARTING,
    RUNNING,
    STOPPING,
    STOPPED,
    /** The process ended without being asked to, or never became ready. */
    CRASHED,
    /** The root is unreachable, so the real state is unknown. */
    LOST;

    /** Whether the instance occupies resources on its root. */
    public boolean isActive() {
        return this == PREPARING || this == STARTING || this == RUNNING || this == STOPPING;
    }

    /** Whether the state counts towards the instances a group already has. */
    public boolean isAlive() {
        return this == PENDING || this == PREPARING || this == STARTING || this == RUNNING;
    }
}
