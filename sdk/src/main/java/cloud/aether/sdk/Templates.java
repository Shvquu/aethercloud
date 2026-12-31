package cloud.aether.sdk;

import cloud.aether.api.model.Rollout;
import cloud.aether.api.model.TemplateRequest;
import cloud.aether.api.model.TemplateView;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static cloud.aether.sdk.Transport.body;
import static cloud.aether.sdk.Transport.encode;
import static cloud.aether.sdk.Transport.query;

/** Templates and their rollout. */
public final class Templates {
    private final Transport http;

    Templates(Transport http) {
        this.http = http;
    }

    public CompletableFuture<List<TemplateView>> list() {
        return http.list("/templates", TemplateView.class);
    }

    private static String one(String name) {
        return "/templates/" + encode(name);
    }

    public CompletableFuture<TemplateView> get(String name) {
        return http.get(one(name), TemplateView.class);
    }

    public CompletableFuture<TemplateView> create(TemplateRequest request) {
        return http.send("POST", "/templates", request, TemplateView.class);
    }

    public CompletableFuture<TemplateView> update(String name, TemplateRequest request) {
        return http.send("PATCH", one(name), request, TemplateView.class);
    }

    public CompletableFuture<Void> delete(String name) {
        return http.run("DELETE", one(name), null);
    }

    /** Uploads a zip archive as the next version. */
    public CompletableFuture<TemplateView> upload(String name, Path zip, String note) {
        return http.upload(one(name) + "/versions" + query("note", note), zip, "application/zip", TemplateView.class);
    }

    /** Adds a version that nodes download from an HTTPS server. */
    public CompletableFuture<TemplateView> addRemoteVersion(String name, String url, String sha256, String note) {
        return http.send("POST", one(name) + "/versions", body("url", url, "sha256", sha256, "note", note), TemplateView.class);
    }

    public CompletableFuture<Path> download(String name, int version, Path target) {
        return http.download(one(name) + "/versions/" + version + "/archive", target);
    }

    public CompletableFuture<TemplateView> activate(String name, int version) {
        return http.send("POST", one(name) + "/versions/" + version + "/activate", null, TemplateView.class);
    }

    /**
     * Restarts the instances that use the template one by one with a version.
     *
     * @param version  null for the active version
     * @param rollback return to the previous version if an instance does not come up
     */
    public CompletableFuture<Rollout> deploy(String name, Integer version, boolean rollback) {
        return http.send("POST", one(name) + "/deploy", body("version", version, "rollback", rollback), Rollout.class);
    }

    public CompletableFuture<Rollout> rollout(String name) {
        return http.get(one(name) + "/deploy", Rollout.class);
    }
}
