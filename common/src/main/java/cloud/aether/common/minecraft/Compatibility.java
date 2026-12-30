package cloud.aether.common.minecraft;

import java.util.List;
import java.util.Optional;

/**
 * Which Minecraft releases AETHER supports and what each needs from its host. New releases inside a known family are
 * accepted without an AETHER update; anything outside the families is rejected because its requirements are unknown.
 */
public final class Compatibility {
    /**
     * @param minJava lowest Java feature release the server software starts on
     */
    public record Family(String name, MinecraftVersion from, MinecraftVersion before, int minJava) {
        boolean contains(MinecraftVersion version) {
            return version.atLeast(from) && !version.atLeast(before);
        }
    }

    /** Java required by Velocity 4 and newer. Velocity 3 needs {@link #VELOCITY_3_JAVA}. */
    public static final int VELOCITY_4_JAVA = 25;
    public static final int VELOCITY_3_JAVA = 21;

    private static final List<Family> FAMILIES = List.of(
        new Family("1.21.x", MinecraftVersion.parse("1.21"), MinecraftVersion.parse("1.22"), 21),
        new Family("26.1 - 26.3", MinecraftVersion.parse("26.1"), MinecraftVersion.parse("26.4"), 25));

    /** Officially released versions, oldest first. Shown as suggestions; families decide what is accepted. */
    public static final List<String> RELEASES = List.of(
        "1.21", "1.21.1", "1.21.2", "1.21.3", "1.21.4", "1.21.5", "1.21.6", "1.21.7", "1.21.8", "1.21.9", "1.21.10", "1.21.11",
        "26.1", "26.1.1", "26.1.2", "26.2", "26.3");

    private Compatibility() {
    }

    public static List<Family> families() {
        return FAMILIES;
    }

    public static Optional<Family> familyOf(MinecraftVersion version) {
        return FAMILIES.stream().filter(f -> f.contains(version)).findFirst();
    }

    /** Java feature release needed for {@code software} at {@code version}. */
    public static int requiredJava(SoftwareType software, String version) {
        return switch (software) {
            case VELOCITY -> version.startsWith("3.") ? VELOCITY_3_JAVA : VELOCITY_4_JAVA;
            case PAPER, PURPUR -> familyOf(MinecraftVersion.parse(version))
                .orElseThrow(() -> new IllegalArgumentException("Minecraft " + version + " is not supported by AETHER"))
                .minJava();
            case CUSTOM -> 21;
        };
    }
}
