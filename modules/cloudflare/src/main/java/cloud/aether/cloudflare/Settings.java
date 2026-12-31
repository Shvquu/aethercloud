package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;

import java.net.URI;

/**
 * Configuration of the module. Every field is optional.
 *
 * @param dryRun                calculate and show changes but never write to Cloudflare
 * @param syncIntervalSeconds   pause between full comparisons with Cloudflare; changes in the network are applied at once
 * @param healthIntervalSeconds pause between checks of what public DNS answers; 0 turns them off
 * @param allowPrivateAddresses publish addresses from private networks, for DNS that only serves an internal network
 * @param spectrum              turns on the management of Spectrum applications, a paid Cloudflare product
 * @param changeLogSize         number of changes to remember
 * @param apiUrl                address of the Cloudflare API
 * @param resolverUrl           DNS-over-HTTPS resolver with JSON answers, for the health checks
 */
record Settings(Boolean dryRun, Integer syncIntervalSeconds, Integer healthIntervalSeconds, Boolean allowPrivateAddresses, Boolean spectrum,
                Integer changeLogSize, String apiUrl, String resolverUrl) {
    Settings {
        dryRun = dryRun != null && dryRun;
        syncIntervalSeconds = within("syncIntervalSeconds", syncIntervalSeconds, 300, 30, 86_400);
        healthIntervalSeconds = healthIntervalSeconds != null && healthIntervalSeconds == 0 ? 0 : within("healthIntervalSeconds", healthIntervalSeconds, 300, 30, 86_400);
        allowPrivateAddresses = allowPrivateAddresses != null && allowPrivateAddresses;
        spectrum = spectrum != null && spectrum;
        changeLogSize = within("changeLogSize", changeLogSize, 1000, 10, 100_000);
        apiUrl = secure("apiUrl", apiUrl, "https://api.cloudflare.com/client/v4");
        resolverUrl = secure("resolverUrl", resolverUrl, "https://cloudflare-dns.com/dns-query");
    }

    private static int within(String name, Integer value, int fallback, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw AetherException.invalid(name + " must be between " + min + " and " + max);
        }
        return value == null ? fallback : value;
    }

    /** The token travels with every call, so anything but TLS is refused, except on this machine. */
    private static String secure(String name, String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            var uri = URI.create(value.strip());
            boolean local = "http".equals(uri.getScheme()) && ("127.0.0.1".equals(uri.getHost()) || "localhost".equals(uri.getHost()));
            if (uri.getHost() != null && ("https".equals(uri.getScheme()) || local) && uri.getUserInfo() == null && uri.getQuery() == null) {
                return value.strip().replaceAll("/+$", "");
            }
        } catch (IllegalArgumentException e) {
            // Reported below.
        }
        throw AetherException.invalid(name + " must be an https URL");
    }
}
