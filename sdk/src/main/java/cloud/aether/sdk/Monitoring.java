package cloud.aether.sdk;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.CrashReport;
import cloud.aether.api.model.MetricSeries;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.query;

/** Metrics history, alerts and crashes. */
public final class Monitoring {
    private final Transport http;

    Monitoring(Transport http) {
        this.http = http;
    }

    /** History of the whole network; {@code range} such as {@code 30m}, {@code 6h} or {@code 7d}. */
    public CompletableFuture<MetricSeries> metrics(String range) {
        return http.get("/monitoring/metrics" + query("range", range), MetricSeries.class);
    }

    public CompletableFuture<List<AlertView>> openAlerts() {
        return http.list("/monitoring/alerts", AlertView.class);
    }

    public CompletableFuture<List<AlertView>> recentAlerts(int limit) {
        return http.list("/monitoring/alerts" + query("open", false, "limit", limit), AlertView.class);
    }

    public CompletableFuture<List<CrashReport>> crashes(int limit) {
        return http.list("/monitoring/crashes" + query("limit", limit), CrashReport.class);
    }
}
