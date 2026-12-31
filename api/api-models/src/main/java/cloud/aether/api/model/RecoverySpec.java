package cloud.aether.api.model;

/**
 * What happens to instances that fail.
 *
 * @param onRootFailure      replacement policy when the instance's root becomes unreachable
 * @param restartOnCrash     start a crashed instance again on the same root
 * @param maxCrashes         crashes within {@code crashWindowSeconds} after which the instance stays down
 */
public record RecoverySpec(RootFailurePolicy onRootFailure, Integer rootFailureDelaySeconds, Boolean restartOnCrash,
                           Integer maxCrashes, Integer crashWindowSeconds) {
    public enum RootFailurePolicy {
        /** Provision a replacement from templates on a healthy root. Data on the failed root is not carried over. */
        REPROVISION,
        /** Wait for the root to come back. */
        WAIT
    }

    public RecoverySpec {
        // onRootFailure stays null until the group resolves it: persistent groups wait, others are replaced.
        rootFailureDelaySeconds = rootFailureDelaySeconds == null ? 30 : rootFailureDelaySeconds;
        restartOnCrash = restartOnCrash == null || restartOnCrash;
        maxCrashes = maxCrashes == null ? 3 : maxCrashes;
        crashWindowSeconds = crashWindowSeconds == null ? 600 : crashWindowSeconds;
    }

    public static RecoverySpec defaults() {
        return new RecoverySpec(null, null, null, null, null);
    }
}
