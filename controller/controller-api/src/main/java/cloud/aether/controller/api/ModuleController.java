package cloud.aether.controller.api;

import cloud.aether.api.model.ModuleView;
import cloud.aether.api.model.Permissions;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Json;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;

@RestController
@RequestMapping("/api/v1/modules")
class ModuleController {
    private static final int MAX_BODY = 1024 * 1024;

    private final ModuleHost modules;

    ModuleController(ModuleHost modules) {
        this.modules = modules;
    }

    @GetMapping
    @RequirePermission(Permissions.MODULES_READ)
    List<ModuleView> list() {
        return modules.list();
    }

    @GetMapping("/{id}")
    @RequirePermission(Permissions.MODULES_READ)
    ModuleView get(@PathVariable String id) {
        return modules.get(id);
    }

    @PostMapping("/{id}/enable")
    @RequirePermission(Permissions.MODULES_WRITE)
    ModuleView enable(@PathVariable String id) {
        return modules.setEnabled(id, true);
    }

    @PostMapping("/{id}/disable")
    @RequirePermission(Permissions.MODULES_WRITE)
    ModuleView disable(@PathVariable String id) {
        return modules.setEnabled(id, false);
    }

    /** Replaces the configuration and restarts the module. Secrets that are sent back masked keep their value. */
    @PutMapping("/{id}/config")
    @RequirePermission(Permissions.MODULES_WRITE)
    ModuleView configure(@PathVariable String id, @RequestBody JsonNode config) {
        return modules.configure(id, config);
    }

    /** Endpoints of the module itself. The module host checks the permission each route declares. */
    @RequestMapping("/{id}/api/**")
    @Access(Access.Level.SIGNED_IN)
    ResponseEntity<Object> call(@PathVariable String id, HttpServletRequest request) throws IOException {
        var prefix = "/api/v1/modules/" + id + "/api";
        var path = java.net.URLDecoder.decode(request.getRequestURI().substring(prefix.length()).replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
        var query = new HashMap<String, String>();
        request.getParameterMap().forEach((name, values) -> query.put(name, values[0]));
        var data = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (data.length > MAX_BODY) {
            throw AetherException.invalid("The request body is larger than 1 MiB");
        }
        JsonNode body;
        try {
            body = data.length == 0 ? null : Json.mapper().readTree(data);
        } catch (JacksonException e) {
            throw AetherException.invalid("The request body is not valid JSON");
        }
        Web.audit(request, "path", path);
        var result = modules.call(Web.require(request), id, request.getMethod(), path, query, body);
        return result == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(result);
    }
}
