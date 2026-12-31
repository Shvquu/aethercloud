package cloud.aether.node.deployment;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.common.util.SafePaths;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** ZIP archives of instance directories. The directory may be in use while it is copied. */
public final class BackupArchive {
    /** Files that changed within this time are likely to change again while they are read. */
    private static final Duration HOT = Duration.ofMinutes(5);
    private static final int ATTEMPTS = 3;
    private static final int BUFFER = 256 * 1024;
    /** Minecraft holds a lock on it, and creates it again. */
    private static final String SESSION_LOCK = "session.lock";

    /** Called often; ends the work by throwing. */
    @FunctionalInterface
    public interface Check {
        void run() throws IOException;
    }

    /**
     * @param size     bytes of the archive
     * @param data     bytes of the files in it
     * @param changed  files that changed while they were read, so their copy may be damaged
     * @param links    symbolic links, which are not followed
     */
    public record Result(long size, long data, int files, String sha256, List<String> changed, List<String> links) {
    }

    private final Path file;

    public BackupArchive(Path file) {
        this.file = file;
    }

    /**
     * Writes the archive. It gets its name when it is complete.
     *
     * @param minFree the archive is given up before less space than this is left on its disk
     */
    public Result write(Path directory, List<String> exclude, long minFree, Check check) throws IOException {
        createPrivateDirectory(file.getParent());
        var part = part(file);
        var hot = file.resolveSibling(file.getFileName() + ".hot.part");
        Files.deleteIfExists(part);
        createPrivateFile(part);
        try (var channel = FileChannel.open(part, StandardOpenOption.WRITE)) {
            var out = new Counting(java.nio.channels.Channels.newOutputStream(channel), Hashing.sha256(), () -> {
                check.run();
                requireSpace(file.getParent(), minFree, "the backup");
            });
            var writer = new Writer(directory, excluded(exclude), hot, check);
            try (var zip = new ZipOutputStream(new BufferedOutputStream(out, BUFFER))) {
                zip.setLevel(Deflater.BEST_SPEED); // Worlds are compressed already.
                writer.zip = zip;
                Files.walkFileTree(directory, writer);
                zip.finish();
                zip.flush();
                channel.force(true);
            }
            var result = new Result(out.count, writer.data, writer.files, HexFormat.of().formatHex(out.digest.digest()), writer.changed, writer.links);
            Files.move(part, file, StandardCopyOption.ATOMIC_MOVE);
            return result;
        } finally {
            Files.deleteIfExists(part);
            Files.deleteIfExists(hot);
        }
    }

    /** Fails unless the archive is exactly what was written. */
    public void verify(String sha256, Check check) throws IOException {
        var digest = Hashing.sha256();
        try (var in = Files.newInputStream(file)) {
            copy(in, new DigestOutputStream(OutputStream.nullOutputStream(), digest), Long.MAX_VALUE, check);
        } catch (NoSuchFileException e) {
            throw AetherException.notFound("Backup archive", file.toString());
        }
        if (!HexFormat.of().formatHex(digest.digest()).equals(sha256)) {
            throw new AetherException(ErrorCode.INTERNAL, "The archive " + file + " is damaged: its checksum is wrong");
        }
    }

    public void extract(Path target, Check check) throws IOException {
        Files.createDirectories(target);
        try (var zip = new ZipFile(file.toFile())) {
            for (var entries = zip.entries(); entries.hasMoreElements(); ) {
                check.run();
                var entry = entries.nextElement();
                var path = SafePaths.resolve(target, entry.getName());
                if (entry.isDirectory()) {
                    Files.createDirectories(path);
                    continue;
                }
                Files.createDirectories(path.getParent());
                try (var in = zip.getInputStream(entry); var out = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                    copy(in, out, Long.MAX_VALUE, check);
                }
                if (entry.getLastModifiedTime() != null) {
                    Files.setLastModifiedTime(path, entry.getLastModifiedTime());
                }
            }
        }
    }

    /** Moves the files that a backup leaves out from the replaced directory to the restored one. */
    public static void carryOver(Path from, Path to, List<String> exclude) throws IOException {
        var excluded = excluded(exclude);
        var files = new ArrayList<Path>();
        try (var walk = Files.walk(from)) {
            walk.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)).filter(f -> matches(excluded, from.relativize(f))).forEach(files::add);
        }
        for (var source : files) {
            var target = SafePaths.resolve(to, from.relativize(source).toString());
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(target.getParent());
                Files.move(source, target);
            }
        }
    }

    public static void requireSpace(Path directory, long minFree, String purpose) throws IOException {
        long free = Files.getFileStore(directory).getUsableSpace();
        if (free < minFree) {
            throw AetherException.conflict("Not enough disk space for " + purpose + ": " + free / (1024 * 1024) + " MB are free in " + directory
                + ", and " + minFree / (1024 * 1024) + " MB are needed");
        }
    }

    /** Backups contain secrets such as passwords of plugins, so only the agent's user may read them. */
    public static void createPrivateDirectory(Path directory) throws IOException {
        if (Files.isDirectory(directory)) {
            return;
        }
        Files.createDirectories(directory.getParent());
        if (isPosix(directory.getParent())) {
            Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectory(directory);
        }
    }

    private static void createPrivateFile(Path file) throws IOException {
        if (isPosix(file.getParent())) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(file);
        }
    }

    private static boolean isPosix(Path directory) throws IOException {
        return Files.getFileStore(directory).supportsFileAttributeView("posix");
    }

    private static Path part(Path file) {
        return file.resolveSibling(file.getFileName() + ".part");
    }

    private static List<PathMatcher> excluded(List<String> patterns) {
        return patterns.stream().map(p -> FileSystems.getDefault().getPathMatcher("glob:" + p)).toList();
    }

    private static boolean matches(List<PathMatcher> excluded, Path relative) {
        return excluded.stream().anyMatch(m -> m.matches(relative));
    }

    /** @param limit bytes to copy at most: a file that grows while it is read has no end otherwise */
    private static long copy(InputStream in, OutputStream out, long limit, Check check) throws IOException {
        var buffer = new byte[BUFFER];
        long total = 0;
        for (int read; total < limit && (read = in.read(buffer, 0, (int) Math.min(buffer.length, limit - total))) >= 0; ) {
            check.run();
            out.write(buffer, 0, read);
            total += read;
        }
        return total;
    }

    /** Counts and hashes what reaches the disk. */
    private static final class Counting extends FilterOutputStream {
        private static final long CHECK_EVERY = 64L * 1024 * 1024;
        private final MessageDigest digest;
        private final Check check;
        private long count;
        private long nextCheck;

        Counting(OutputStream out, MessageDigest digest, Check check) {
            super(out);
            this.digest = digest;
            this.check = check;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            if (count >= nextCheck) {
                nextCheck = count + CHECK_EVERY;
                check.run();
            }
            out.write(data, offset, length);
            digest.update(data, offset, length);
            count += length;
        }

        @Override
        public void close() throws IOException {
            flush(); // The channel is closed by its owner, after it was forced to the disk.
        }
    }

    private static final class Writer extends SimpleFileVisitor<Path> {
        private final Path root;
        private final List<PathMatcher> excluded;
        private final Path hot;
        private final Check check;
        private final List<String> changed = new ArrayList<>();
        private final List<String> links = new ArrayList<>();
        private ZipOutputStream zip;
        private long data;
        private int files;

        Writer(Path root, List<PathMatcher> excluded, Path hot, Check check) {
            this.root = root;
            this.excluded = excluded;
            this.hot = hot;
            this.check = check;
        }

        private String name(Path path) {
            return root.relativize(path).toString().replace('\\', '/');
        }

        @Override
        public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
            check.run();
            if (directory.equals(root)) {
                return FileVisitResult.CONTINUE;
            }
            if (matches(excluded, root.relativize(directory))) {
                return FileVisitResult.SKIP_SUBTREE;
            }
            zip.putNextEntry(new ZipEntry(name(directory) + "/"));
            zip.closeEntry();
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path source, BasicFileAttributes attributes) throws IOException {
            check.run();
            if (matches(excluded, root.relativize(source)) || source.getFileName().toString().equals(SESSION_LOCK)) {
                return FileVisitResult.CONTINUE;
            }
            if (attributes.isSymbolicLink()) {
                links.add(name(source));
            } else if (attributes.isRegularFile()) {
                try {
                    add(source, attributes);
                } catch (NoSuchFileException e) {
                    // Deleted since the directory was listed.
                }
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path source, IOException failure) throws IOException {
            if (failure instanceof NoSuchFileException) {
                return FileVisitResult.CONTINUE;
            }
            // A backup that silently misses files is worse than none.
            throw failure;
        }

        private void add(Path source, BasicFileAttributes attributes) throws IOException {
            if (attributes.lastModifiedTime().toInstant().isBefore(Instant.now().minus(HOT))) {
                if (!append(source, source, attributes.lastModifiedTime())) {
                    changed.add(name(source));
                }
                return;
            }
            // Copied first, because an entry cannot be taken back out of the archive.
            boolean stable = false;
            for (int attempt = 0; attempt < ATTEMPTS && !stable; attempt++) {
                var before = version(source);
                try (var in = Files.newInputStream(source);
                     var out = Files.newOutputStream(hot, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                    copy(in, out, before.size(), check);
                }
                stable = Files.size(hot) == before.size() && Objects.equals(before, version(source));
            }
            append(hot, source, attributes.lastModifiedTime());
            if (!stable) {
                changed.add(name(source));
            }
        }

        /** Returns whether {@code content} stayed the same meanwhile. */
        private boolean append(Path content, Path source, FileTime modified) throws IOException {
            var before = version(content);
            try (var in = Files.newInputStream(content)) {
                var entry = new ZipEntry(name(source));
                entry.setLastModifiedTime(modified);
                zip.putNextEntry(entry);
                long size = copy(in, zip, before.size(), check);
                zip.closeEntry();
                data += size;
                files++;
                return size == before.size() && Files.exists(content) && before.equals(version(content));
            }
        }

        private static Version version(Path file) throws IOException {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return new Version(attributes.size(), attributes.lastModifiedTime());
        }

        private record Version(long size, FileTime modified) {
        }
    }
}
