package cloud.aether.controller.api;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.controller.security.Principal;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Request attributes shared by the filter, the interceptor and the endpoints. */
final class Web {
    static final String COOKIE = "aether_session";
    /** Browsers cannot add this header to a cross-site form post, so its presence proves a deliberate call. */
    static final String CLIENT_HEADER = "X-Aether-Client";
    static final String REQUEST_ID = "aether.request-id";
    static final String IP = "aether.ip";
    private static final String PRINCIPAL = "aether.principal";
    private static final String AUDIT = "aether.audit";

    private Web() {
    }

    static Optional<Principal> principal(HttpServletRequest request) {
        return Optional.ofNullable((Principal) request.getAttribute(PRINCIPAL));
    }

    static Principal require(HttpServletRequest request) {
        return principal(request).orElseThrow(() -> new AetherException(ErrorCode.UNAUTHENTICATED, "Sign in or send an API token"));
    }

    static void principal(HttpServletRequest request, Principal principal) {
        request.setAttribute(PRINCIPAL, principal);
    }

    static String ip(HttpServletRequest request) {
        return (String) request.getAttribute(IP);
    }

    /** Adds a detail to the audit entry of the current request. Never pass secrets. */
    static void audit(HttpServletRequest request, String key, Object value) {
        details(request).put(key, value);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> details(HttpServletRequest request) {
        var details = (Map<String, Object>) request.getAttribute(AUDIT);
        if (details == null) {
            details = new LinkedHashMap<>();
            request.setAttribute(AUDIT, details);
        }
        return details;
    }

    static Optional<String> bearer(HttpServletRequest request) {
        var header = request.getHeader("Authorization");
        return header != null && header.regionMatches(true, 0, "Bearer ", 0, 7) ? Optional.of(header.substring(7).strip()) : Optional.empty();
    }

    static Optional<String> cookie(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (cookie.getName().equals(COOKIE) && !cookie.getValue().isEmpty()) {
                    return Optional.of(cookie.getValue());
                }
            }
        }
        return Optional.empty();
    }
}
