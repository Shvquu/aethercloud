package cloud.aether.sdk;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceView;

import java.util.List;
import java.util.concurrent.CompletableFuture;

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

    public CompletableFuture<List<InstanceView>> instances(String name) {
        return http.list(one(name) + "/instances", InstanceView.class);
    }
}
