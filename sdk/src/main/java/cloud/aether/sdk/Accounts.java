package cloud.aether.sdk;

import cloud.aether.api.model.ApiTokenRequest;
import cloud.aether.api.model.ApiTokenView;
import cloud.aether.api.model.AuditEntry;
import cloud.aether.api.model.Login;
import cloud.aether.api.model.Page;
import cloud.aether.api.model.RoleView;
import cloud.aether.api.model.UserRequest;
import cloud.aether.api.model.UserView;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.encode;
import static cloud.aether.sdk.Transport.query;

/** Sign-in, users, roles, API tokens and the audit log. */
public final class Accounts {
    private final Transport http;

    Accounts(Transport http) {
        this.http = http;
    }

    /** Signs in. Pass the token of the answer to {@link AetherClient#token(String)} to use the session. */
    public CompletableFuture<Login.Response> login(String username, String password) {
        return http.send("POST", "/auth/login", new Login.Request(username, password), Login.Response.class);
    }

    public CompletableFuture<Void> logout() {
        return http.run("POST", "/auth/logout", null);
    }

    public CompletableFuture<Login.Identity> me() {
        return http.get("/auth/me", Login.Identity.class);
    }

    public CompletableFuture<Void> changePassword(String current, String next) {
        return http.run("POST", "/auth/password", new Login.ChangePassword(current, next));
    }

    public CompletableFuture<List<Login.Session>> sessions() {
        return http.list("/auth/sessions", Login.Session.class);
    }

    public CompletableFuture<Void> endSession(String id) {
        return http.run("DELETE", "/auth/sessions/" + encode(id), null);
    }

    public CompletableFuture<List<UserView>> users() {
        return http.list("/users", UserView.class);
    }

    public CompletableFuture<UserView> createUser(UserRequest request) {
        return http.send("POST", "/users", request, UserView.class);
    }

    /** Changes the fields that are not null. */
    public CompletableFuture<UserView> updateUser(String id, UserRequest request) {
        return http.send("PATCH", "/users/" + encode(id), request, UserView.class);
    }

    public CompletableFuture<Void> deleteUser(String id) {
        return http.run("DELETE", "/users/" + encode(id), null);
    }

    public CompletableFuture<List<RoleView>> roles() {
        return http.list("/roles", RoleView.class);
    }

    public CompletableFuture<RoleView> createRole(RoleView role) {
        return http.send("POST", "/roles", role, RoleView.class);
    }

    public CompletableFuture<RoleView> updateRole(RoleView role) {
        return http.send("PUT", "/roles/" + encode(role.name()), role, RoleView.class);
    }

    public CompletableFuture<Void> deleteRole(String name) {
        return http.run("DELETE", "/roles/" + encode(name), null);
    }

    public CompletableFuture<List<String>> permissions() {
        return http.list("/permissions", String.class);
    }

    public CompletableFuture<List<ApiTokenView>> tokens() {
        return http.list("/tokens", ApiTokenView.class);
    }

    /** {@link ApiTokenView#token()} of the answer is the secret. It cannot be read again. */
    public CompletableFuture<ApiTokenView> createToken(ApiTokenRequest request) {
        return http.send("POST", "/tokens", request, ApiTokenView.class);
    }

    public CompletableFuture<Void> revokeToken(String id) {
        return http.run("DELETE", "/tokens/" + encode(id), null);
    }

    /** Newest entries first. {@code before} is {@link Page#next()} of the previous page; filters may be null. */
    public CompletableFuture<Page<AuditEntry>> audit(String actor, String action, String before, int limit) {
        return http.call("GET", "/audit" + query("actor", actor, "action", action, "before", before, "limit", limit), null,
            Transport.JSON.getTypeFactory().constructParametricType(Page.class, AuditEntry.class));
    }
}
