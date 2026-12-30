package cloud.aether.sdk;

import cloud.aether.api.model.Enrollment;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.MetricSeries;
import cloud.aether.api.model.RootGroup;
import cloud.aether.api.model.RootRequest;
import cloud.aether.api.model.RootView;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.body;
import static cloud.aether.sdk.Transport.encode;
import static cloud.aether.sdk.Transport.query;

/** Root servers. An id or a name identifies a root. */
public final class Roots {
    private final Transport http;

    Roots(Transport http) {
        this.http = http;
    }

    public CompletableFuture<List<RootView>> list() {
        return http.list("/roots", RootView.class);
    }

    private static String one(String id) {
        return "/roots/" + encode(id);
    }

    public CompletableFuture<RootView> get(String id) {
        return http.get(one(id), RootView.class);
    }

    /** Registers a root. The answer has the token for its node agent. */
    public CompletableFuture<Enrollment> register(RootRequest request) {
        return http.send("POST", "/roots", request, Enrollment.class);
    }

    /** Changes the fields that are not null. */
    public CompletableFuture<RootView> update(String id, RootRequest request) {
        return http.send("PATCH", one(id), request, RootView.class);
    }

    public CompletableFuture<Void> delete(String id, boolean force) {
        return http.run("DELETE", one(id) + query("force", force), null);
    }

    /** A new token for a reinstalled machine. */
    public CompletableFuture<Enrollment> renewEnrollment(String id) {
        return http.send("POST", one(id) + "/enrollment", null, Enrollment.class);
    }

    public CompletableFuture<RootView> maintenance(String id, boolean enabled) {
        return http.send("POST", one(id) + "/maintenance", body("enabled", enabled), RootView.class);
    }

    /** Moves instances to other roots. */
    public CompletableFuture<RootView> drain(String id, boolean enabled) {
        return http.send("POST", one(id) + "/drain", body("enabled", enabled), RootView.class);
    }

    public CompletableFuture<RootView> enable(String id) {
        return http.send("POST", one(id) + "/enable", null, RootView.class);
    }

    public CompletableFuture<RootView> disable(String id) {
        return http.send("POST", one(id) + "/disable", null, RootView.class);
    }

    public CompletableFuture<MetricSeries> statistics(String id, String range) {
        return http.get(one(id) + "/statistics" + query("range", range), MetricSeries.class);
    }

    public CompletableFuture<List<InstanceView>> instances(String id) {
        return http.list(one(id) + "/instances", InstanceView.class);
    }

    public CompletableFuture<List<RootGroup>> groups() {
        return http.list("/root-groups", RootGroup.class);
    }

    public CompletableFuture<RootGroup> saveGroup(String name, String description) {
        return http.send("PUT", "/root-groups/" + encode(name), body("description", description), RootGroup.class);
    }

    public CompletableFuture<Void> deleteGroup(String name) {
        return http.run("DELETE", "/root-groups/" + encode(name), null);
    }
}
