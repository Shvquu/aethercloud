package cloud.aether.common.util;

import cloud.aether.common.AetherException;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/** Path handling for untrusted relative paths. */
public final class SafePaths {
    private SafePaths() {
    }

    /** Resolves {@code relative} below {@code root}; rejects traversal and symbolic links that leave the root. */
    public static Path resolve(Path root, String relative) {
        var base = root.toAbsolutePath().normalize();
        Path target;
        try {
            target = base.resolve(relative.replace('\\', '/')).normalize();
        } catch (InvalidPathException e) {
            throw AetherException.invalid("Invalid path: " + relative);
        }
        if (!target.startsWith(base)) {
            throw AetherException.invalid("Path leaves its directory: " + relative);
        }
        try {
            var existing = target;
            while (!Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                existing = existing.getParent();
            }
            if (Files.exists(base) && existing.startsWith(base) && !existing.toRealPath().startsWith(base.toRealPath())) {
                throw AetherException.invalid("Path leaves its directory: " + relative);
            }
        } catch (IOException e) {
            throw AetherException.invalid("Path cannot be resolved: " + relative);
        }
        return target;
    }

    /** Deletes a directory tree without following symbolic links. */
    public static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) {
                    throw failure;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
