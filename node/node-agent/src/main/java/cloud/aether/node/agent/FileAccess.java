package cloud.aether.node.agent;

import cloud.aether.api.model.FileContent;
import cloud.aether.api.model.FileEntry;
import cloud.aether.common.AetherException;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.common.util.SafePaths;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** Lets operators look at and edit text files inside an instance directory, and nowhere else. */
final class FileAccess {
    private static final long MAX_SIZE = 1024 * 1024;
    private static final int MAX_ENTRIES = 5000;

    private FileAccess() {
    }

    static List<FileEntry> list(Path root, String relative) {
        var directory = SafePaths.resolve(root, relative == null ? "" : relative);
        if (!Files.isDirectory(directory)) {
            throw AetherException.notFound("Directory", String.valueOf(relative));
        }
        try (var children = Files.list(directory)) {
            var entries = new ArrayList<FileEntry>();
            for (var child : children.sorted().limit(MAX_ENTRIES).toList()) {
                var attributes = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                entries.add(new FileEntry(root.toAbsolutePath().normalize().relativize(child).toString().replace('\\', '/'), attributes.isDirectory(),
                    attributes.isDirectory() ? 0 : attributes.size(), attributes.lastModifiedTime().toInstant()));
            }
            return entries;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static FileContent read(Path root, String relative) {
        var file = file(root, relative);
        try {
            if (!Files.isRegularFile(file)) {
                throw AetherException.notFound("File", relative);
            }
            if (Files.size(file) > MAX_SIZE) {
                throw AetherException.invalid("Files larger than 1 MiB cannot be edited here");
            }
            var data = Files.readAllBytes(file);
            return new FileContent(relative, StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString(), Hashing.sha256Hex(data));
        } catch (CharacterCodingException e) {
            throw AetherException.invalid(relative + " is not a text file");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static FileContent write(Path root, FileContent content) {
        var file = file(root, content.path());
        if (content.content() == null || content.content().length() > MAX_SIZE) {
            throw AetherException.invalid("content is missing or larger than 1 MiB");
        }
        try {
            if (Files.exists(file) && (content.sha256() == null || !Hashing.sha256Hex(file).equalsIgnoreCase(content.sha256()))) {
                throw AetherException.conflict(content.path() + " has changed since it was read");
            }
            Files.createDirectories(file.getParent());
            var part = Files.createTempFile(file.getParent(), ".aether", ".part");
            Files.writeString(part, content.content());
            if (Files.exists(file) && Files.getFileStore(file).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(part, Files.getPosixFilePermissions(file));
            }
            Files.move(part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return new FileContent(content.path(), content.content(), Hashing.sha256Hex(content.content().getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path file(Path root, String relative) {
        if (relative == null || relative.isBlank()) {
            throw AetherException.invalid("path is required");
        }
        return SafePaths.resolve(root, relative);
    }
}
