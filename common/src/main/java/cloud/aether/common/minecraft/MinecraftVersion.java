package cloud.aether.common.minecraft;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.regex.Pattern;

/** A release version in either scheme: {@code 1.21.11} (up to 2025) or {@code 26.1.2} (year based). */
public record MinecraftVersion(int major, int minor, int patch) implements Comparable<MinecraftVersion> {
    private static final Pattern FORMAT = Pattern.compile("(\\d{1,4})\\.(\\d{1,4})(?:\\.(\\d{1,4}))?");

    @JsonCreator
    public static MinecraftVersion parse(String text) {
        var matcher = FORMAT.matcher(text == null ? "" : text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not a Minecraft release version: " + text);
        }
        var patch = matcher.group(3);
        return new MinecraftVersion(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
            patch == null ? 0 : Integer.parseInt(patch));
    }

    @Override
    public int compareTo(MinecraftVersion other) {
        int byMajor = Integer.compare(major, other.major);
        int byMinor = Integer.compare(minor, other.minor);
        return byMajor != 0 ? byMajor : byMinor != 0 ? byMinor : Integer.compare(patch, other.patch);
    }

    public boolean atLeast(MinecraftVersion other) {
        return compareTo(other) >= 0;
    }

    @JsonValue
    @Override
    public String toString() {
        return major + "." + minor + (patch == 0 ? "" : "." + patch);
    }
}
