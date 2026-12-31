package cloud.aether.node.deployment;

import cloud.aether.common.AetherVersion;
import cloud.aether.common.config.Validatable;

import java.net.URI;
import java.util.function.Consumer;

/**
 * Where server software comes from.
 *
 * @param paperApi          PaperMC download service, used for Paper and Velocity
 * @param purpurApi         Purpur download service
 * @param contact           address of the operator (URL or e-mail) for the User-Agent header, as PaperMC asks for
 * @param allowExperimental also use builds that are not marked stable
 * @param localDirectory    directory with operator-provided jars named {@code <type>-<version>.jar}, which win over downloads
 */
public record SoftwareConfig(String paperApi, String purpurApi, String contact, boolean allowExperimental, String localDirectory) implements Validatable {
    public SoftwareConfig {
        paperApi = paperApi == null ? "https://fill.papermc.io/v3" : paperApi;
        purpurApi = purpurApi == null ? "https://api.purpurmc.org/v2" : purpurApi;
    }

    public static SoftwareConfig defaults() {
        return new SoftwareConfig(null, null, null, false, null);
    }

    public String userAgent() {
        return "AETHER-CloudSystem/" + AetherVersion.current() + (contact == null || contact.isBlank() ? "" : " (" + contact.replaceAll("[^\\x20-\\x7E]", "") + ")");
    }

    @Override
    public void validate(Consumer<String> problems) {
        for (var url : new String[] {paperApi, purpurApi}) {
            try {
                if (!"https".equals(URI.create(url).getScheme()) && !"http".equals(URI.create(url).getScheme())) {
                    problems.accept("software: not a URL: " + url);
                }
            } catch (IllegalArgumentException e) {
                problems.accept("software: not a URL: " + url);
            }
        }
    }
}
