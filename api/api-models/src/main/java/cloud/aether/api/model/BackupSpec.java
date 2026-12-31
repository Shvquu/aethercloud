package cloud.aether.api.model;

import java.nio.file.FileSystems;
import java.util.List;
import java.util.function.Consumer;

/**
 * Backups of the persistent instances of a group.
 *
 * @param intervalHours hours between automatic backups; 0 makes none
 * @param time          time of day the hours are counted from, such as {@code 04:00}, in the time zone of the controller
 * @param keep          automatic backups to keep of each instance; backups made by hand stay until somebody deletes them
 * @param exclude       glob patterns of files that are left out, relative to the directory of the instance
 */
public record BackupSpec(int intervalHours, String time, Integer keep, List<String> exclude) {
    /** What the server software creates again by itself. */
    public static final List<String> REGENERATED = List.of("cache/**", "libraries/**", "versions/**", "logs/**");
    private static final int MAX_INTERVAL = 24 * 31;

    public BackupSpec {
        time = time == null ? "04:00" : time;
        keep = keep == null ? 7 : keep;
        exclude = exclude == null ? REGENERATED : List.copyOf(exclude);
    }

    public static BackupSpec defaults() {
        return new BackupSpec(0, null, null, null);
    }

    void validate(Consumer<String> problems) {
        if (intervalHours < 0 || intervalHours > MAX_INTERVAL) {
            problems.accept("backup interval-hours must be between 0 and " + MAX_INTERVAL);
        }
        if (!time.matches("([01]\\d|2[0-3]):[0-5]\\d")) {
            problems.accept("backup time must be a time of day such as 04:00");
        }
        if (keep < 1 || keep > 365) {
            problems.accept("backup keep must be between 1 and 365");
        }
        for (var pattern : exclude) {
            try {
                FileSystems.getDefault().getPathMatcher("glob:" + pattern);
            } catch (IllegalArgumentException e) {
                problems.accept("backup exclude contains an invalid pattern: " + pattern);
            }
        }
    }
}
