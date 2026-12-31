package cloud.aether.sdk;

import cloud.aether.api.model.ModuleView;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.encode;

/** Modules of the controller. */
public final class Modules {
    private final Transport http;

    Modules(Transport http) {
        this.http = http;
    }

    public CompletableFuture<List<ModuleView>> list() {
        return http.list("/modules", ModuleView.class);
    }

    public CompletableFuture<ModuleView> get(String id) {
        return http.get("/modules/" + encode(id), ModuleView.class);
    }

    public CompletableFuture<ModuleView> enable(String id) {
        return http.send("POST", "/modules/" + encode(id) + "/enable", null, ModuleView.class);
    }

    public CompletableFuture<ModuleView> disable(String id) {
        return http.send("POST", "/modules/" + encode(id) + "/disable", null, ModuleView.class);
    }

    public CompletableFuture<ModuleView> configure(String id, Object config) {
        return http.send("PUT", "/modules/" + encode(id) + "/config", config, ModuleView.class);
    }

    /** Calls an endpoint of the module; {@code path} starts with a slash. */
    public CompletableFuture<JsonNode> call(String id, String method, String path, Object body) {
        return http.send(method, "/modules/" + encode(id) + "/api" + path, body, JsonNode.class);
    }
}
