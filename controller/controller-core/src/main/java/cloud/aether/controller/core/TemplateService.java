package cloud.aether.controller.core;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.TemplateRequest;
import cloud.aether.api.model.TemplateView;
import cloud.aether.api.model.TemplateView.TemplateScope;
import cloud.aether.api.model.TemplateView.TemplateStorage;
import cloud.aether.common.AetherException;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.common.util.Ids;
import cloud.aether.common.util.SafePaths;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.TemplateRepository;
import cloud.aether.protocol.Protocol;
import cloud.aether.protocol.message.NodeMessages.TemplateChunk;
import cloud.aether.protocol.message.NodeMessages.TemplateLayer;
import org.springframework.dao.DataIntegrityViolationException;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Templates and their immutable versions. Central archives are stored as {@code <directory>/<template>/<version>.zip};
 * nodes fetch them in chunks over their existing connection and verify the digest.
 */
public final class TemplateService {
    private static final long MAX_ARCHIVE = 4L * 1024 * 1024 * 1024;
    private static final int MAX_FILES = 50_000;
    private static final long MAX_UNPACKED = 16L * 1024 * 1024 * 1024;
    private static final int MAX_DEPTH = 10;

    /** What a node applies, plus the merged variables of all layers. */
    public record Resolved(List<TemplateLayer> layers, Map<String, String> variables) {
    }

    private final TemplateRepository repository;
    private final GroupRepository groups;
    private final EventBus events;
    private final Path directory;
    private final ReentrantLock versionLock = new ReentrantLock();

    public TemplateService(TemplateRepository repository, GroupRepository groups, EventBus events, Path directory) {
        this.repository = repository;
        this.groups = groups;
        this.events = events;
        this.directory = directory;
    }

    public List<TemplateView> list() {
        return repository.findAll();
    }

    public TemplateView get(String name) {
        return repository.find(name).orElseThrow(() -> AetherException.notFound("Template", name));
    }

    public TemplateView create(TemplateRequest request) {
        Ids.requireName("Template name", request.name());
        if (repository.findAll().stream().anyMatch(t -> t.name().equalsIgnoreCase(request.name()))) {
            throw AetherException.conflict("Template '" + request.name() + "' already exists");
        }
        return save(request, null);
    }

    public TemplateView update(String name, TemplateRequest request) {
        return save(request, get(name));
    }

    private TemplateView save(TemplateRequest request, TemplateView existing) {
        var name = existing == null ? request.name() : existing.name();
        if (existing != null && request.storage() != null && request.storage() != existing.storage()) {
            throw AetherException.invalid("The storage of a template cannot be changed");
        }
        var variables = request.variables() == null ? Map.<String, String>of() : request.variables();
        for (var key : variables.keySet()) {
            if (!key.matches("[A-Za-z0-9._-]+")) {
                throw AetherException.invalid("Invalid variable name: " + key);
            }
        }
        var parent = request.parent() == null || request.parent().isBlank() ? null : get(request.parent()).name();
        var template = new TemplateView(name, request.scope() == null ? TemplateScope.GROUP : request.scope(), parent,
            existing != null ? existing.storage() : request.storage() == null ? TemplateStorage.CENTRAL : request.storage(), request.description(),
            existing == null ? null : existing.activeVersion(), request.exclusions() == null ? List.of() : request.exclusions(), variables, List.of(), null);
        checkInheritance(template);
        repository.save(template);
        changed(name);
        return get(name);
    }

    private void checkInheritance(TemplateView template) {
        var next = template.parent();
        for (int depth = 0; next != null; depth++) {
            if (next.equals(template.name()) || depth > MAX_DEPTH) {
                throw AetherException.invalid("Template inheritance must not form a cycle or be deeper than " + MAX_DEPTH);
            }
            next = get(next).parent();
        }
    }

    public void delete(String name) {
        get(name);
        var users = groups.findAll().stream().filter(g -> g.templates().contains(name)).map(GroupSpec::name).toList();
        if (!users.isEmpty()) {
            throw AetherException.conflict("Template is used by: " + String.join(", ", users));
        }
        try {
            repository.delete(name);
            SafePaths.deleteTree(directory.resolve(name));
        } catch (DataIntegrityViolationException e) {
            throw AetherException.conflict("Other templates inherit from '" + name + "'");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        changed(name);
    }

    /** Stores an uploaded zip archive as the next version and activates it. */
    public TemplateView upload(String name, InputStream archive, String note, String author) {
        var template = get(name);
        if (template.storage() != TemplateStorage.CENTRAL) {
            throw AetherException.invalid("Only CENTRAL templates accept uploads");
        }
        Path temp = null;
        try {
            Files.createDirectories(directory.resolve(name));
            temp = Files.createTempFile(directory.resolve(name), "upload", ".tmp");
            store(archive, temp);
            int files = inspect(temp);
            var sha256 = Hashing.sha256Hex(temp);
            versionLock.lock();
            try {
                int version = nextVersion(get(name));
                Files.move(temp, archive(name, version), StandardCopyOption.REPLACE_EXISTING);
                repository.addVersion(name, new TemplateView.Version(version, sha256, Files.size(archive(name, version)), files, null, note, author, null));
            } finally {
                versionLock.unlock();
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    temp.toFile().deleteOnExit();
                }
            }
        }
        changed(name);
        return get(name);
    }

    private static void store(InputStream archive, Path target) throws IOException {
        var buffer = new byte[64 * 1024];
        long size = 0;
        try (var out = Files.newOutputStream(target)) {
            for (int n; (n = archive.read(buffer)) > 0; ) {
                size += n;
                if (size > MAX_ARCHIVE) {
                    throw AetherException.invalid("A template archive can have at most 4 GiB");
                }
                out.write(buffer, 0, n);
            }
        }
    }

    /** Registers an archive on an HTTPS server as the next version. */
    public TemplateView addRemoteVersion(String name, String url, String sha256, String note, String author) {
        var template = get(name);
        if (template.storage() != TemplateStorage.HTTP) {
            throw AetherException.invalid("Only HTTP templates take a URL");
        }
        if (url == null || !url.startsWith("https://") || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw AetherException.invalid("An https:// URL and the archive's SHA-256 in lower-case hex are required");
        }
        versionLock.lock();
        try {
            repository.addVersion(name, new TemplateView.Version(nextVersion(get(name)), sha256, 0, 0, url, note, author, null));
        } finally {
            versionLock.unlock();
        }
        changed(name);
        return get(name);
    }

    public TemplateView activate(String name, int version) {
        if (get(name).versions().stream().noneMatch(v -> v.version() == version)) {
            throw AetherException.notFound("Template version", name + "@" + version);
        }
        repository.activate(name, version);
        changed(name);
        return get(name);
    }

    public Path archiveOf(String name, int version) {
        var template = get(name);
        if (template.storage() != TemplateStorage.CENTRAL || template.versions().stream().noneMatch(v -> v.version() == version)) {
            throw AetherException.notFound("Template archive", name + "@" + version);
        }
        return archive(name, version);
    }

    private Path archive(String name, int version) {
        return directory.resolve(name).resolve(version + ".zip");
    }

    private static int nextVersion(TemplateView template) {
        return template.versions().stream().mapToInt(TemplateView.Version::version).max().orElse(0) + 1;
    }

    private void changed(String name) {
        events.publish(EventTypes.CONFIGURATION_CHANGED, Permissions.TEMPLATES_READ, Map.of("kind", "template", "name", name));
    }

    /** Rejects archives that are broken, unreasonably large or try to write outside their directory. */
    private static int inspect(Path file) throws IOException {
        int files = 0;
        long unpacked = 0;
        try (var zip = new ZipFile(file.toFile())) {
            var root = Path.of("/template");
            for (var entries = zip.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                if (entry.getName().contains("\\") || !root.resolve(entry.getName()).normalize().startsWith(root) || entry.getName().startsWith("/")) {
                    throw AetherException.invalid("The archive contains an unsafe path: " + entry.getName());
                }
                if (!entry.isDirectory()) {
                    files++;
                    unpacked += Math.max(0, entry.getSize());
                }
                if (files > MAX_FILES || unpacked > MAX_UNPACKED) {
                    throw AetherException.invalid("The archive is too large");
                }
            }
        } catch (ZipException e) {
            throw AetherException.invalid("Not a valid zip archive: " + e.getMessage());
        }
        return files;
    }

    /** Collects the layers for an instance: global templates, the group's templates with their parents, then the instance's own. */
    public Resolved resolve(GroupSpec group, String instanceName) {
        var all = new HashMap<String, TemplateView>();
        repository.findAll().forEach(t -> all.put(t.name(), t));
        var ordered = new LinkedHashMap<String, TemplateView>();
        all.values().stream().filter(t -> t.scope() == TemplateScope.GLOBAL).sorted(java.util.Comparator.comparing(TemplateView::name))
            .forEach(t -> addWithParents(t.name(), all, ordered));
        group.templates().forEach(name -> addWithParents(name, all, ordered));
        var own = all.get(instanceName);
        if (own != null && own.scope() == TemplateScope.SERVER) {
            addWithParents(instanceName, all, ordered);
        }
        var layers = new ArrayList<TemplateLayer>();
        var variables = new HashMap<String, String>();
        for (var template : ordered.values()) {
            variables.putAll(template.variables());
            if (template.storage() == TemplateStorage.NODE_LOCAL) {
                layers.add(new TemplateLayer(template.name(), template.storage(), 0, null, null, template.exclusions()));
                continue;
            }
            if (template.activeVersion() == null) {
                throw AetherException.conflict("Template '" + template.name() + "' has no files yet; upload a version first");
            }
            var version = template.versions().stream().filter(v -> v.version() == template.activeVersion()).findFirst().orElseThrow();
            layers.add(new TemplateLayer(template.name(), template.storage(), version.version(), version.sha256(), version.source(), template.exclusions()));
        }
        variables.putAll(group.variables());
        return new Resolved(layers, variables);
    }

    private static void addWithParents(String name, Map<String, TemplateView> all, Map<String, TemplateView> ordered) {
        var chain = new ArrayList<TemplateView>();
        var visited = new java.util.HashSet<String>();
        for (var next = name; next != null && visited.add(next); ) {
            var template = all.get(next);
            if (template == null) {
                throw AetherException.conflict("Template '" + next + "' does not exist");
            }
            chain.addFirst(template);
            next = template.parent();
        }
        chain.forEach(t -> ordered.putIfAbsent(t.name(), t));
    }

    /** Names of the groups whose instances contain files of the template. */
    public Set<String> affectedGroups(String name) {
        get(name);
        var affected = new java.util.TreeSet<String>();
        for (var group : groups.findAll()) {
            try {
                if (resolve(group, "").layers().stream().anyMatch(l -> l.name().equals(name))) {
                    affected.add(group.name());
                }
            } catch (AetherException e) {
                // The group has another broken template; it cannot start anyway.
            }
        }
        return affected;
    }

    public TemplateChunk chunk(String name, int version, long offset) {
        try (var file = new RandomAccessFile(archiveOf(name, version).toFile(), "r")) {
            if (offset < 0 || offset > file.length()) {
                throw AetherException.invalid("Offset is outside the archive");
            }
            file.seek(offset);
            var data = new byte[(int) Math.min(Protocol.CHUNK_SIZE, file.length() - offset)];
            file.readFully(data);
            return new TemplateChunk(Base64.getEncoder().encodeToString(data), offset + data.length == file.length());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
