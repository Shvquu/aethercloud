package cloud.aether.sdk;

import cloud.aether.api.model.LogLines;
import cloud.aether.api.model.MetricSeries;
import cloud.aether.api.model.NodeView;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.encode;
import static cloud.aether.sdk.Transport.query;

/** Node agents. */
public final class Nodes {
    private final Transport http;

    Nodes(Transport http) {
        this.http = http;
    }

    public CompletableFuture<List<NodeView>> list() {
        return http.list("/nodes", NodeView.class);
    }

    public CompletableFuture<NodeView> get(String id) {
        return http.get("/nodes/" + encode(id), NodeView.class);
    }

    public CompletableFuture<MetricSeries> statistics(String id, String range) {
        return http.get("/nodes/" + encode(id) + "/statistics" + query("range", range), MetricSeries.class);
    }

    /** Restarts the agent. Its servers keep running. */
    public CompletableFuture<Void> restart(String id) {
        return http.run("POST", "/nodes/" + encode(id) + "/restart", null);
    }

    public CompletableFuture<LogLines> logs(String id, int lines) {
        return http.get("/nodes/" + encode(id) + "/logs" + query("lines", lines), LogLines.class);
    }
}
