package cloud.aether.api.model;

/** Connectivity of a node agent as seen by the controller. */
public enum NodeStatus {
    /** Registered but the agent has never enrolled. */
    AWAITING_ENROLLMENT,
    ONLINE,
    /** Heartbeats are late; the node keeps its work but gets nothing new. */
    DEGRADED,
    /** The connection is gone and recovery policies apply. */
    UNREACHABLE
}
