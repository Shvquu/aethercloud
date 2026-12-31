package cloud.aether.controller.api;

import cloud.aether.api.model.ApiError;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Ids;
import cloud.aether.common.util.Json;
import cloud.aether.controller.security.AccountService;
import cloud.aether.controller.security.IpRange;
import cloud.aether.controller.security.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** First stop of every request: identifies the caller, limits the rate and sets the security headers. */
@Component
@Order(0)
class SecurityFilter extends OncePerRequestFilter {
    /** Enough for a text file of 1 MiB in JSON. Template archives are streamed to disk and have a limit of their own. */
    private static final int MAX_BODY = 8 * 1024 * 1024;
    private static final int MAX_ANONYMOUS_BODY = 16 * 1024;
    private static final List<String> ARCHIVES = List.of("application/zip", "application/octet-stream");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final AccountService accounts;
    private final RateLimiter limiter;
    private final List<String> trustedProxies;
    private final boolean https;

    SecurityFilter(AccountService accounts, ControllerConfig config, Clock clock) {
        this.accounts = accounts;
        this.limiter = new RateLimiter(config.security().requestsPerMinute(), clock);
        this.trustedProxies = config.security().trustedProxies();
        this.https = config.http().tls();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        var requestId = Ids.next("req");
        request.setAttribute(Web.REQUEST_ID, requestId);
        var ip = clientAddress(request);
        request.setAttribute(Web.IP, ip);
        response.setHeader("X-Request-Id", requestId);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "same-origin");
        response.setHeader("Permissions-Policy", "camera=(), geolocation=(), microphone=()");
        if (https) {
            response.setHeader("Strict-Transport-Security", "max-age=31536000");
        }
        // The decoded path, because /%61pi/ reaches the API as well.
        if (!request.getServletPath().startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }
        response.setHeader("Cache-Control", "no-store");
        try (var ignored = MDC.putCloseable("request", requestId)) {
            authenticate(request, ip);
            limiter.acquire(Web.principal(request).map(p -> p.tokenId() != null ? p.tokenId() : p.userId()).orElse("ip:" + ip));
        } catch (AetherException e) {
            fail(request, response, e);
            return;
        }
        var signedIn = Web.principal(request).isPresent();
        var archive = signedIn && request.getContentType() != null && ARCHIVES.stream().anyMatch(request.getContentType()::startsWith);
        chain.doFilter(archive ? request : new LimitedRequest(request, signedIn ? MAX_BODY : MAX_ANONYMOUS_BODY), response);
    }

    private void authenticate(HttpServletRequest request, String ip) {
        var bearer = Web.bearer(request);
        var secret = bearer.or(() -> Web.cookie(request));
        if (secret.isEmpty()) {
            return;
        }
        var principal = accounts.authenticate(secret.get(), ip);
        if (principal.isEmpty()) {
            if (bearer.isPresent()) {
                // Failed guesses count against the address.
                limiter.acquire("ip:" + ip);
                throw new AetherException(ErrorCode.UNAUTHENTICATED, "The token is unknown, expired, revoked or not allowed from this address");
            }
            return; // An expired cookie must not block the login page.
        }
        if (bearer.isEmpty() && !SAFE_METHODS.contains(request.getMethod()) && request.getHeader(Web.CLIENT_HEADER) == null) {
            throw new AetherException(ErrorCode.FORBIDDEN, "Requests that use the session cookie need the header " + Web.CLIENT_HEADER);
        }
        Web.principal(request, principal.get());
    }

    /** The right-most address that is not one of our own reverse proxies; anything further left can be forged. */
    private String clientAddress(HttpServletRequest request) {
        var address = request.getRemoteAddr();
        if (trustedProxies.isEmpty()) {
            return address;
        }
        // A proxy may add a header of its own after one that the client sent.
        var hops = String.join(",", Collections.list(request.getHeaders("X-Forwarded-For"))).split(",");
        for (int i = hops.length - 1; i >= 0 && IpRange.anyContains(trustedProxies, address); i--) {
            var hop = hops[i].strip();
            if (!IpRange.isValid(hop) || hop.contains("/")) {
                break;
            }
            address = hop;
        }
        return address;
    }

    static void fail(HttpServletRequest request, HttpServletResponse response, AetherException e) throws IOException {
        response.setStatus(e.code().httpStatus());
        response.setContentType("application/json");
        response.getOutputStream().write(Json.mapper().writeValueAsBytes(
            new ApiError(e.code().name(), e.getMessage(), List.of(), (String) request.getAttribute(Web.REQUEST_ID))));
    }
}
