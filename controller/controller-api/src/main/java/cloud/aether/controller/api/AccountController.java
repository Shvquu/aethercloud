package cloud.aether.controller.api;

import cloud.aether.api.model.ApiTokenRequest;
import cloud.aether.api.model.ApiTokenView;
import cloud.aether.api.model.AuditEntry;
import cloud.aether.api.model.Page;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RoleView;
import cloud.aether.api.model.UserRequest;
import cloud.aether.api.model.UserView;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.security.AccountService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/** Users, roles, API tokens and the audit log. */
@RestController
@RequestMapping("/api/v1")
class AccountController {
    private final AccountService accounts;
    private final ControllerCore core;
    private final ModuleHost modules;

    AccountController(AccountService accounts, ControllerCore core, ModuleHost modules) {
        this.accounts = accounts;
        this.core = core;
        this.modules = modules;
    }

    @GetMapping("/users")
    @RequirePermission(Permissions.USERS_READ)
    List<UserView> users() {
        return accounts.users();
    }

    @PostMapping("/users")
    @RequirePermission(Permissions.USERS_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    UserView createUser(@RequestBody UserRequest request, HttpServletRequest http) {
        Web.audit(http, "user", String.valueOf(request.username()));
        return accounts.createUser(Web.require(http), request);
    }

    @PatchMapping("/users/{id}")
    @RequirePermission(Permissions.USERS_WRITE)
    UserView updateUser(@PathVariable String id, @RequestBody UserRequest request, HttpServletRequest http) {
        return accounts.updateUser(Web.require(http), id, request);
    }

    @DeleteMapping("/users/{id}")
    @RequirePermission(Permissions.USERS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteUser(@PathVariable String id, HttpServletRequest http) {
        accounts.deleteUser(Web.require(http), id);
    }

    @GetMapping("/roles")
    @RequirePermission(Permissions.USERS_READ)
    List<RoleView> roles() {
        return accounts.roles();
    }

    @PostMapping("/roles")
    @RequirePermission(Permissions.USERS_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    RoleView createRole(@RequestBody RoleView role, HttpServletRequest http) {
        Web.audit(http, "role", String.valueOf(role.name()));
        return accounts.saveRole(Web.require(http), role, true);
    }

    @PutMapping("/roles/{name}")
    @RequirePermission(Permissions.USERS_WRITE)
    RoleView updateRole(@PathVariable String name, @RequestBody RoleView role, HttpServletRequest http) {
        return accounts.saveRole(Web.require(http), new RoleView(name, role.description(), role.permissions(), false), false);
    }

    @DeleteMapping("/roles/{name}")
    @RequirePermission(Permissions.USERS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteRole(@PathVariable String name, HttpServletRequest http) {
        accounts.deleteRole(Web.require(http), name);
    }

    /** Every permission that roles and tokens can contain. */
    @GetMapping("/permissions")
    @Access(Access.Level.SIGNED_IN)
    List<String> permissions() {
        var all = new ArrayList<>(Permissions.CORE);
        all.addAll(modules.permissions());
        return all;
    }

    /** The caller's own tokens, or everybody's with the permission to manage accounts. */
    @GetMapping("/tokens")
    @Access(Access.Level.SIGNED_IN)
    List<ApiTokenView> tokens(HttpServletRequest http) {
        return accounts.tokens(Web.require(http));
    }

    /** The answer contains the secret, which cannot be shown again. */
    @PostMapping("/tokens")
    @RequirePermission(Permissions.TOKENS_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    ApiTokenView createToken(@RequestBody ApiTokenRequest request, HttpServletRequest http) {
        Web.audit(http, "token", String.valueOf(request.name()));
        return accounts.createToken(Web.require(http), request);
    }

    @DeleteMapping("/tokens/{id}")
    @Access(Access.Level.SIGNED_IN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revokeToken(@PathVariable String id, HttpServletRequest http) {
        accounts.revokeToken(Web.require(http), id);
    }

    @GetMapping("/audit")
    @RequirePermission(Permissions.AUDIT_READ)
    Page<AuditEntry> audit(@RequestParam(required = false) String actor, @RequestParam(required = false) String action,
                           @RequestParam(required = false) Long before, @RequestParam(defaultValue = "100") int limit) {
        return core.audit().find(actor, action, before, Ranges.limit(limit, 500));
    }
}
