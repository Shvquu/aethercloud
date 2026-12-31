package cloud.aether.api.model;

import cloud.aether.common.config.Validatable;

import java.util.function.Consumer;

/**
 * Automatic scaling of a group.
 *
 * @param minPlayers         group-wide player count below which only {@code min-servers} instances are kept
 * @param maxPlayers         player capacity of one instance
 * @param scaleUpThreshold   percent of the group's capacity in use that adds an instance
 * @param scaleDownThreshold percent below which an empty instance is removed
 * @param cpuThreshold       average instance CPU percent (of its limit) that also adds an instance; 0 disables it
 * @param cooldownSeconds    pause between two scaling actions of the group
 * @param manualCount        operator override: exactly this many instances while set
 */
public record ScalingSpec(Boolean enabled, int minPlayers, int maxPlayers, int scaleUpThreshold, int scaleDownThreshold,
                          int cpuThreshold, int cooldownSeconds, Integer manualCount) implements Validatable {
    public ScalingSpec {
        enabled = enabled != null && enabled;
        maxPlayers = maxPlayers == 0 ? 100 : maxPlayers;
        scaleUpThreshold = scaleUpThreshold == 0 ? 80 : scaleUpThreshold;
        scaleDownThreshold = scaleDownThreshold == 0 ? 20 : scaleDownThreshold;
        cooldownSeconds = cooldownSeconds == 0 ? 60 : cooldownSeconds;
    }

    public static ScalingSpec defaults() {
        return new ScalingSpec(false, 0, 0, 0, 0, 0, 0, null);
    }

    public ScalingSpec withManualCount(Integer count) {
        return new ScalingSpec(enabled, minPlayers, maxPlayers, scaleUpThreshold, scaleDownThreshold, cpuThreshold, cooldownSeconds, count);
    }

    @Override
    public void validate(Consumer<String> problems) {
        if (minPlayers < 0) {
            problems.accept("scaling.min-players must not be negative");
        }
        if (maxPlayers < 1 || maxPlayers > 10_000) {
            problems.accept("scaling.max-players must be between 1 and 10000");
        }
        if (scaleUpThreshold < 1 || scaleUpThreshold > 100) {
            problems.accept("scaling.scale-up-threshold must be between 1 and 100");
        }
        if (scaleDownThreshold < 0 || scaleDownThreshold >= scaleUpThreshold) {
            problems.accept("scaling.scale-down-threshold must be lower than scale-up-threshold");
        }
        if (cpuThreshold < 0 || cpuThreshold > 100) {
            problems.accept("scaling.cpu-threshold must be between 0 and 100");
        }
        if (cooldownSeconds < 5) {
            problems.accept("scaling.cooldown-seconds must be at least 5");
        }
        if (manualCount != null && (manualCount < 0 || manualCount > 1000)) {
            problems.accept("scaling.manual-count must be between 0 and 1000");
        }
    }
}
