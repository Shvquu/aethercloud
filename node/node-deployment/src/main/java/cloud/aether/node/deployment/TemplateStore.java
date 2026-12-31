package cloud.aether.node.deployment;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Ids;
import cloud.aether.protocol.message.NodeMessages.TemplateChunk;
import cloud.aether.protocol.message.NodeMessages.TemplateFetch;
import cloud.aether.protocol.message.NodeMessages.TemplateLayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/** Local copies of template versions. Versions never change, so a cached archive stays valid. */
public final class TemplateStore {
    private static final Logger LOG = LoggerFactory.getLogger(TemplateStore.class);
    private static final int KEEP_VERSIONS = 5;

    /** One per template, so that a slow download delays only the servers that need it. */
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final Path cache;
    private final Path localTemplates;
    private final Downloads downloads;
    private final Function<TemplateFetch, TemplateChunk> controller;

    /**
     * @param localTemplates directory of NODE_LOCAL templates
     * @param controller     fetches a chunk of a central template
     */
    public TemplateStore(Path cache, Path localTemplates, Downloads downloads, Function<TemplateFetch, TemplateChunk> controller) {
        this.cache = cache;
        this.localTemplates = localTemplates;
        this.downloads = downloads;
        this.controller = controller;
    }

    /** A zip archive or, for node-local templates, a directory. */
    public Path locate(TemplateLayer layer) {
        Ids.requireName("Template name", layer.name());
        var lock = locks.computeIfAbsent(layer.name(), name -> new ReentrantLock());
        lock.lock();
        try {
            return switch (layer.storage()) {
                case NODE_LOCAL -> {
                    var directory = localTemplates.resolve(layer.name());
                    if (!Files.isDirectory(directory)) {
                        throw new AetherException(ErrorCode.NOT_FOUND, "Template '" + layer.name() + "' is node-local, but " + directory + " does not exist");
                    }
                    yield directory;
                }
                case CENTRAL, HTTP -> {
                    if (!layer.sha256().matches("[0-9a-f]{64}")) {
                        throw AetherException.invalid("Template '" + layer.name() + "' has no valid checksum");
                    }
                    var archive = cache.resolve(layer.name()).resolve(layer.version() + "-" + layer.sha256().substring(0, 16) + ".zip");
                    if (!Files.isRegularFile(archive)) {
                        if (layer.source() != null) {
                            downloads.file(layer.source(), archive, "SHA-256", layer.sha256());
                        } else {
                            fetch(layer, archive);
                        }
                        prune(archive.getParent(), archive);
                    }
                    yield archive;
                }
            };
        } finally {
            lock.unlock();
        }
    }

    private void fetch(TemplateLayer layer, Path target) {
        try {
            Files.createDirectories(target.getParent());
            var part = Files.createTempFile(target.getParent(), "fetch", ".part");
            try {
                try (var out = Files.newOutputStream(part)) {
                    long offset = 0;
                    for (boolean last = false; !last; ) {
                        var chunk = controller.apply(new TemplateFetch(layer.name(), layer.version(), offset));
                        var data = Base64.getDecoder().decode(chunk.data());
                        out.write(data);
                        offset += data.length;
                        last = chunk.last();
                        if (data.length == 0 && !last) {
                            throw new IOException("the controller sent an empty chunk");
                        }
                    }
                }
                if (!Downloads.digest(part, "SHA-256").equals(layer.sha256())) {
                    throw new IOException("checksum mismatch");
                }
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
                LOG.info("Fetched template {} version {}", layer.name(), layer.version());
            } finally {
                Files.deleteIfExists(part);
            }
        } catch (IOException e) {
            throw new AetherException(ErrorCode.UPSTREAM_FAILED, "Cannot fetch template '" + layer.name() + "': " + e.getMessage(), e);
        }
    }

    private static void prune(Path directory, Path keep) {
        try (var files = Files.list(directory)) {
            for (var old : files.filter(f -> f.toString().endsWith(".zip") && !f.equals(keep))
                .sorted(Comparator.comparing((Path f) -> f.toFile().lastModified()).reversed()).skip(KEEP_VERSIONS - 1L).toList()) {
                Files.deleteIfExists(old);
            }
        } catch (IOException e) {
            LOG.debug("Cannot clean {}", directory, e);
        }
    }
}
