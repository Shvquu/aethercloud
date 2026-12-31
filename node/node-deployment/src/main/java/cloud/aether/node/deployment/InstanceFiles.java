package cloud.aether.node.deployment;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.SafePaths;
import cloud.aether.protocol.message.NodeMessages.StartInstance;
import cloud.aether.protocol.message.NodeMessages.TemplateLayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * Assembles the working directory of an instance.
 *
 * <p>Dynamic instances get a new directory for each start. The directory of a persistent instance is kept: templates are
 * applied when it is created and again when their versions change, and every file they replace is saved before.
 */
public final class InstanceFiles {
    private static final Logger LOG = LoggerFactory.getLogger(InstanceFiles.class);
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Za-z0-9._-]+)}");
    private static final Set<String> TEXT = Set.of("yml", "yaml", "properties", "toml", "json", "conf", "cfg", "ini", "txt");
    private static final long MAX_TEXT = 1024 * 1024;
    private static final long MAX_UNPACKED = 8L * 1024 * 1024 * 1024;
    /** Bookkeeping of AETHER inside an instance directory. */
    static final String META = ".aether";
    private static final int KEEP_BACKUPS = 5;

    private final TemplateStore templates;
    private final Path plugins;

    /** @param plugins directory with the AETHER plugin jars that are installed into every instance */
    public InstanceFiles(TemplateStore templates, Path plugins) {
        this.templates = templates;
        this.plugins = plugins;
    }

    public void prepare(StartInstance start, String node, Path directory) {
        try {
            if (!start.persistent()) {
                SafePaths.deleteTree(directory);
            }
            Files.createDirectories(directory);
            var variables = variables(start, node);
            var applied = directory.resolve(META).resolve("templates");
            var wanted = signature(start.templates());
            if (!Files.exists(applied) || !Files.readString(applied).equals(wanted)) {
                applyTemplates(start, variables, directory, Files.exists(applied));
                Files.createDirectories(applied.getParent());
                Files.writeString(applied, wanted);
            }
            installPlugin(start.software(), directory);
            ServerConfiguration.write(start, directory);
        } catch (IOException e) {
            throw new AetherException(ErrorCode.INTERNAL, "Cannot prepare the directory of " + start.name() + ": " + e, e);
        }
    }

    private static Map<String, String> variables(StartInstance start, String node) {
        var variables = new HashMap<>(start.variables());
        variables.put("aether.id", start.instanceId());
        variables.put("aether.name", start.name());
        variables.put("aether.group", start.group());
        variables.put("aether.node", node);
        variables.put("aether.port", String.valueOf(start.port()));
        variables.put("aether.version", start.version());
        variables.put("aether.max-players", String.valueOf(start.maxPlayers()));
        if (start.software() == SoftwareType.CUSTOM) {
            // AETHER does not know its configuration files, so its template has to pass this on.
            variables.put("aether.forwarding-secret", start.forwardingSecret());
        }
        return variables;
    }

    private String signature(List<TemplateLayer> layers) throws IOException {
        var text = new StringBuilder();
        for (var layer : layers) {
            text.append(layer.name()).append('@').append(layer.version()).append('@').append(layer.sha256()).append('@').append(layer.exclusions());
            if (layer.sha256() == null) {
                // Node-local directories have no version, so any newer file counts as a change.
                try (var files = Files.walk(templates.locate(layer))) {
                    text.append(files.mapToLong(f -> f.toFile().lastModified() * 31 + f.toString().hashCode()).sum());
                }
            }
            text.append('\n');
        }
        return text.toString();
    }

    private void applyTemplates(StartInstance start, Map<String, String> variables, Path directory, boolean update) throws IOException {
        // Collected first, so that a broken archive does not leave a mixture of versions behind.
        var staging = directory.resolveSibling(directory.getFileName() + ".staging");
        SafePaths.deleteTree(staging);
        Files.createDirectories(staging);
        try {
            for (var layer : start.templates()) {
                var source = templates.locate(layer);
                var excluded = layer.exclusions() == null ? List.<PathMatcher>of()
                    : layer.exclusions().stream().map(g -> FileSystems.getDefault().getPathMatcher("glob:" + g)).toList();
                if (Files.isDirectory(source)) {
                    copyDirectory(source, staging, excluded, variables);
                } else {
                    unzip(source, staging, excluded, variables);
                }
            }
            var backup = directory.resolve(META).resolve("backups").resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
            try (var files = Files.walk(staging)) {
                for (var file : files.filter(Files::isRegularFile).toList()) {
                    var relative = staging.relativize(file).toString();
                    var target = SafePaths.resolve(directory, relative);
                    if (update && Files.isRegularFile(target) && Files.mismatch(file, target) >= 0) {
                        var saved = backup.resolve(relative);
                        Files.createDirectories(saved.getParent());
                        Files.copy(target, saved, StandardCopyOption.REPLACE_EXISTING);
                    }
                    Files.createDirectories(target.getParent());
                    Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            if (Files.exists(backup)) {
                LOG.info("{}: files replaced by new template versions were saved in {}", start.name(), backup);
                pruneBackups(backup.getParent());
            }
        } finally {
            SafePaths.deleteTree(staging);
        }
    }

    private static void pruneBackups(Path backups) throws IOException {
        try (var entries = Files.list(backups)) {
            for (var old : entries.sorted(java.util.Comparator.reverseOrder()).skip(KEEP_BACKUPS).toList()) {
                SafePaths.deleteTree(old);
            }
        }
    }

    private static boolean isExcluded(String relative, List<PathMatcher> excluded) {
        var path = Path.of(relative);
        return relative.startsWith(META + "/") || excluded.stream().anyMatch(m -> m.matches(path));
    }

    private static void copyDirectory(Path source, Path target, List<PathMatcher> excluded, Map<String, String> variables) throws IOException {
        try (var files = Files.walk(source)) {
            for (var file : files.filter(f -> Files.isRegularFile(f, java.nio.file.LinkOption.NOFOLLOW_LINKS)).toList()) {
                var relative = source.relativize(file).toString();
                if (!isExcluded(relative, excluded)) {
                    try (var in = Files.newInputStream(file)) {
                        write(in, Files.size(file), SafePaths.resolve(target, relative), variables);
                    }
                }
            }
        }
    }

    private static void unzip(Path archive, Path target, List<PathMatcher> excluded, Map<String, String> variables) throws IOException {
        long total = 0;
        try (var zip = new ZipFile(archive.toFile())) {
            for (var entries = zip.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                if (entry.isDirectory() || isExcluded(entry.getName(), excluded)) {
                    continue;
                }
                total += Math.max(0, entry.getSize());
                if (total > MAX_UNPACKED) {
                    throw new IOException("the template unpacks to more than " + MAX_UNPACKED + " bytes");
                }
                try (var in = zip.getInputStream(entry)) {
                    write(in, entry.getSize(), SafePaths.resolve(target, entry.getName()), variables);
                }
            }
        }
    }

    private static void write(InputStream in, long size, Path target, Map<String, String> variables) throws IOException {
        Files.createDirectories(target.getParent());
        var name = target.getFileName().toString();
        var extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (size >= 0 && size <= MAX_TEXT && TEXT.contains(extension)) {
            var data = in.readAllBytes();
            try {
                var text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString();
                Files.writeString(target, substitute(text, variables));
                return;
            } catch (CharacterCodingException e) {
                Files.write(target, data);
                return;
            }
        }
        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Replaces known variables. Unknown ones stay, because plugins use the same notation for their own purposes. */
    static String substitute(String text, Map<String, String> variables) {
        return VARIABLE.matcher(text).replaceAll(m -> Matcher.quoteReplacement(variables.getOrDefault(m.group(1), m.group())));
    }

    private void installPlugin(SoftwareType software, Path directory) throws IOException {
        if (software == SoftwareType.CUSTOM) {
            return;
        }
        var name = software.isProxy() ? "aether-proxy.jar" : "aether-bridge.jar";
        var source = plugins.resolve(name);
        if (!Files.isRegularFile(source)) {
            LOG.warn("{} does not exist; the instance runs without AETHER integration", source);
            return;
        }
        Files.createDirectories(directory.resolve("plugins"));
        Files.copy(source, directory.resolve("plugins").resolve(name), StandardCopyOption.REPLACE_EXISTING);
    }
}
