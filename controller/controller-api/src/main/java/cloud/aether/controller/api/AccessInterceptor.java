package cloud.aether.controller.api;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.controller.core.ControllerCore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.stream.Collectors;

/** Checks permissions before an endpoint runs and records every change, successful or not, in the audit log. */
@Component
class AccessInterceptor implements HandlerInterceptor {
    private static final Logger LOG = LoggerFactory.getLogger(AccessInterceptor.class);

    private final Leadership leadership;
    private final ControllerCore core;

    AccessInterceptor(Leadership leadership, ControllerCore core) {
        this.leadership = leadership;
        this.core = core;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true; // Static files.
        }
        var permission = method.getMethodAnnotation(RequirePermission.class);
        var access = method.getMethodAnnotation(Access.class);
        if (permission == null && access == null) {
            throw new AetherException(ErrorCode.FORBIDDEN, "This endpoint declares no access rule");
        }
        if (permission != null) {
            Web.require(request).require(permission.value());
        } else if (access.value() == Access.Level.SIGNED_IN) {
            Web.require(request);
        }
        if (access == null || !access.standby()) {
            leadership.require();
        }
        return true;
    }

    @Override
    @SuppressWarnings("unchecked")
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception failure) {
        if (!(handler instanceof HandlerMethod) || request.getMethod().equals("GET") || request.getMethod().equals("HEAD")) {
            return;
        }
        try {
            var pattern = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)).replaceFirst("^/api/v1", "");
            var variables = (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
            var target = variables == null ? "" : variables.values().stream().map(String::valueOf).collect(Collectors.joining("/"));
            var principal = Web.principal(request);
            var actor = principal.map(p -> p.auditName()).orElseGet(() -> String.valueOf(Web.details(request).getOrDefault("username", "anonymous")));
            var details = Web.details(request);
            details.put("status", response.getStatus());
            core.audit().append(actor, principal.map(p -> p.tokenId() == null ? "user" : "token").orElse("anonymous"), Web.ip(request),
                request.getMethod() + " " + pattern, target, response.getStatus() < 400, details);
        } catch (RuntimeException e) {
            LOG.error("Cannot write the audit entry for {} {}", request.getMethod(), request.getRequestURI(), e);
        }
    }
}
