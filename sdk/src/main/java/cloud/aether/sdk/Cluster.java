package cloud.aether.sdk;

import cloud.aether.api.model.Finding;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.api.model.SystemStatistics;
import cloud.aether.api.model.SystemStatus;
import cloud.aether.api.model.SystemVersion;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** The installation as a whole. */
public final class Cluster {
    private final Transport http;

    Cluster(Transport http) {
        this.http = http;
    }

    public CompletableFuture<SystemStatus> status() {
        return http.get("/system/status", SystemStatus.class);
    }

    public CompletableFuture<SystemStatistics> statistics() {
        return http.get("/system/statistics", SystemStatistics.class);
    }

    public CompletableFuture<SystemVersion> version() {
        return http.get("/system/version", SystemVersion.class);
    }

    public CompletableFuture<NetworkSettings> settings() {
        return http.get("/system/settings", NetworkSettings.class);
    }

    public CompletableFuture<NetworkSettings> updateSettings(NetworkSettings settings) {
        return http.send("PUT", "/system/settings", settings, NetworkSettings.class);
    }

    public CompletableFuture<List<Finding>> diagnostics() {
        return http.list("/system/diagnostics", Finding.class);
    }

    /** Current metrics in the Prometheus text format. */
    public CompletableFuture<String> prometheus() {
        return http.text("/system/metrics");
    }
}
