package cloud.aether.sdk;

import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.GroupBuilder;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.ProxyEndpoint;
import cloud.aether.common.util.Json;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static cloud.aether.sdk.Transport.body;
import static cloud.aether.sdk.Transport.encode;
import static cloud.aether.sdk.Transport.query;

/** Server groups or proxy groups. */
public final class Groups {
    private final Transport http;
    private final String path;

    Groups(Transport http, String path) {
        this.http = http;
        this.path = path;
    }

    public CompletableFuture<List<GroupSpec>> list() {
        return http.list(path, GroupSpec.class);
    }

    private String one(String name) {
        return path + "/" + encode(name);
    }

    public CompletableFuture<GroupSpec> get(String name) {
        return http.get(one(name), GroupSpec.class);
    }

    public CompletableFuture<GroupSpec> create(GroupSpec spec) {
        return http.send("POST", path, spec, GroupSpec.class);
    }

    /** Replaces the definition. */
    public CompletableFuture<GroupSpec> update(GroupSpec spec) {
        return http.send("PUT", one(spec.name()), spec, GroupSpec.class);
    }

    /**
     * Replaces the definition. Without {@code setFilesAside}, a persistent group whose servers have files cannot become one that is not persistent.
     * With it, the files are moved to {@code discarded} on the root at the next start of each server, which begins with fresh ones.
     */
    public CompletableFuture<GroupSpec> update(GroupSpec spec, boolean setFilesAside) {
        return http.send("PUT", one(spec.name()) + query("setFilesAside", setFilesAside), spec, GroupSpec.class);
    }

    /**
     * Changes settings of a group: {@code edit("BedWars", group -> group.instances(4, 20))}. Only what {@code change} sets to another value is sent,
     * so settings that others change at the same time stay as they are.
     */
    public CompletableFuture<GroupSpec> edit(String name, Consumer<GroupBuilder> change) {
        return edit(name, change, false);
    }

    /** {@code setFilesAside} as in {@link #update(GroupSpec, boolean)}. */
    public CompletableFuture<GroupSpec> edit(String name, Consumer<GroupBuilder> change, boolean setFilesAside) {
        return get(name).thenCompose(before -> {
            var builder = before.edit();
            change.accept(builder);
            return http.send("PATCH", one(before.name()) + query("setFilesAside", setFilesAside), Json.diff(before, builder.build()), GroupSpec.class);
        });
    }

    /** {@code force} also deletes the group's instances. */
    public CompletableFuture<Void> delete(String name, boolean force) {
        return http.run("DELETE", one(name) + query("force", force), null);
    }

    public CompletableFuture<GroupSpec> maintenance(String name, boolean enabled) {
        return http.send("POST", one(name) + "/maintenance", body("enabled", enabled), GroupSpec.class);
    }

    /** Fixes the number of instances; null returns to automatic scaling. */
    public CompletableFuture<GroupSpec> scale(String name, Integer count) {
        return http.send("POST", one(name) + "/scale", body("count", count), GroupSpec.class);
    }

    /** Proxies of a proxy group that can take new players, best first. {@code strategy} and {@code origin} may be null. */
    public CompletableFuture<List<ProxyEndpoint>> endpoints(String name, String strategy, ClientOrigin origin) {
        var from = origin == null ? ClientOrigin.UNKNOWN : origin;
        return http.list(one(name) + "/endpoints" + query("strategy", strategy, "region", from.region(), "latitude", from.latitude(), "longitude", from.longitude()),
            ProxyEndpoint.class);
    }

    public CompletableFuture<List<InstanceView>> instances(String name) {
        return http.list(one(name) + "/instances", InstanceView.class);
    }
}
