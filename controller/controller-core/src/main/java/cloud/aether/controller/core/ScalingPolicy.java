package cloud.aether.controller.core;

import cloud.aether.api.model.GroupSpec;

import java.time.Duration;
import java.time.Instant;

/** Decides how many instances a group should have. Pure function of its input. */
public final class ScalingPolicy {
    /**
     * @param running    instances accepting players
     * @param starting   wanted instances that are not running yet
     * @param players    players on the running instances
     * @param cpuPercent average CPU use relative to the instances' limits
     */
    public record Load(int running, int starting, int players, double cpuPercent) {
    }

    /**
     * @param reason explanation for the log, or null when nothing changed
     */
    public record Decision(int target, String reason) {
    }

    private ScalingPolicy() {
    }

    public static Decision decide(GroupSpec group, Load load, int currentTarget, Instant lastActionAt, Instant now) {
        var scaling = group.scaling();
        if (scaling.manualCount() != null) {
            int manual = scaling.manualCount();
            return new Decision(manual, manual == currentTarget ? null : "manual override");
        }
        if (!scaling.enabled()) {
            return new Decision(group.minServers(), currentTarget == group.minServers() ? null : "scaling is disabled");
        }
        int current = Math.clamp(currentTarget, group.minServers(), group.maxServers());
        if (current != currentTarget) {
            return new Decision(current, "limits of the group changed");
        }
        if (lastActionAt != null && Duration.between(lastActionAt, now).toSeconds() < scaling.cooldownSeconds()) {
            return new Decision(current, null);
        }
        if (load.starting() > 0) {
            // Their capacity is already on the way; judging the load now would overshoot.
            return new Decision(current, null);
        }
        double capacity = Math.max(1, load.running()) * (double) scaling.maxPlayers();
        double usage = load.players() * 100 / capacity;
        boolean busyCpu = scaling.cpuThreshold() > 0 && load.running() > 0 && load.cpuPercent() >= scaling.cpuThreshold();
        boolean enoughPlayers = load.players() >= scaling.minPlayers();
        if (current < group.maxServers() && (enoughPlayers && usage >= scaling.scaleUpThreshold() || busyCpu)) {
            // Enough instances to bring usage just below the threshold, at least one more.
            int needed = (int) Math.floor(load.players() * 100.0 / (scaling.maxPlayers() * (double) scaling.scaleUpThreshold())) + 1;
            int target = Math.min(group.maxServers(), Math.max(current + 1, needed));
            return new Decision(target, usage >= scaling.scaleUpThreshold()
                ? "%.0f%% of player slots in use".formatted(usage) : "%.0f%% CPU in use".formatted(load.cpuPercent()));
        }
        if (current > group.minServers() && load.running() > 1 && !busyCpu) {
            double usageAfter = load.players() * 100 / ((load.running() - 1) * (double) scaling.maxPlayers());
            boolean fits = usageAfter < scaling.scaleUpThreshold();
            if (fits && (usage <= scaling.scaleDownThreshold() || !enoughPlayers)) {
                return new Decision(current - 1, "only %.0f%% of player slots in use".formatted(usage));
            }
        }
        return new Decision(current, null);
    }
}
