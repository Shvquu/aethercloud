package cloud.aether.controller.security;

import cloud.aether.common.config.Validatable;

import java.util.function.Consumer;

/**
 * @param sessionHours      a session ends after this time without activity
 * @param sessionMaxDays    and at the latest after this time
 * @param requestsPerMinute API limit per account, token or anonymous address
 * @param loginsPerMinute   login attempts per address and per username
 * @param trustedProxies    reverse proxies whose X-Forwarded-For header is believed
 * @param secureCookies     send session cookies over HTTPS only; disable it for plain HTTP on localhost
 */
public record SecurityConfig(int sessionHours, int sessionMaxDays, int requestsPerMinute, int loginsPerMinute,
                             java.util.List<String> trustedProxies, Boolean secureCookies) implements Validatable {
    public SecurityConfig {
        sessionHours = sessionHours == 0 ? 12 : sessionHours;
        sessionMaxDays = sessionMaxDays == 0 ? 14 : sessionMaxDays;
        requestsPerMinute = requestsPerMinute == 0 ? 600 : requestsPerMinute;
        loginsPerMinute = loginsPerMinute == 0 ? 10 : loginsPerMinute;
        trustedProxies = trustedProxies == null ? java.util.List.of() : java.util.List.copyOf(trustedProxies);
        secureCookies = secureCookies == null || secureCookies;
    }

    public static SecurityConfig defaults() {
        return new SecurityConfig(0, 0, 0, 0, null, null);
    }

    @Override
    public void validate(Consumer<String> problems) {
        if (sessionHours < 1 || sessionMaxDays < 1 || requestsPerMinute < 1 || loginsPerMinute < 1) {
            problems.accept("security limits must be positive");
        }
        for (var proxy : trustedProxies) {
            if (!IpRange.isValid(proxy)) {
                problems.accept("security.trusted-proxies contains an invalid address: " + proxy);
            }
        }
    }
}
