package cloud.aether.controller.api;

import cloud.aether.common.AetherException;

import java.time.Duration;
import java.util.regex.Pattern;

/** Time ranges in query parameters: {@code 30m}, {@code 6h}, {@code 7d}. */
final class Ranges {
    private static final Pattern FORMAT = Pattern.compile("(\\d{1,5})([mhd])");

    private Ranges() {
    }

    static Duration parse(String text) {
        var match = FORMAT.matcher(text);
        if (!match.matches()) {
            throw AetherException.invalid("range must look like 30m, 6h or 7d");
        }
        long amount = Long.parseLong(match.group(1));
        return switch (match.group(2)) {
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            default -> Duration.ofDays(amount);
        };
    }

    static int limit(int requested, int maximum) {
        return Math.clamp(requested, 1, maximum);
    }
}
