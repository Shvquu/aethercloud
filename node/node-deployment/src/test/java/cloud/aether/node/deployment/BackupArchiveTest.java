package cloud.aether.node.deployment;

import cloud.aether.common.AetherException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BackupArchiveTest {
    private static final BackupArchive.Check NONE = () -> { };

    @TempDir
    Path directory;
    private Path server;
    private Path file;

    @BeforeEach
    void create() throws IOException {
        server = Files.createDirectories(directory.resolve("server"));
        file = directory.resolve("backups/srv_1/bkp_1.zip");
        write("world/level.dat", "level");
        write("world/region/r.0.0.mca", "chunks");
        write("world/session.lock", "x");
        write("logs/latest.log", "log");
        Files.createDirectories(server.resolve("world/empty"));
    }

    private void write(String name, String content) throws IOException {
        var path = server.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private List<String> names(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(f -> !f.equals(root)).map(f -> root.relativize(f).toString()).sorted().toList();
        }
    }

    @Test
    void restoresWhatWasSaved() throws Exception {
        var modified = FileTime.from(Instant.parse("2026-01-02T03:04:05Z"));
        Files.setLastModifiedTime(server.resolve("world/level.dat"), modified);
        Files.createSymbolicLink(server.resolve("link"), directory);
        var archive = new BackupArchive(file);
        var result = archive.write(server, List.of("logs/**"), 1, NONE);
        assertThat(result.files()).isEqualTo(2);
        assertThat(result.data()).isEqualTo(11);
        assertThat(result.size()).isEqualTo(Files.size(file));
        assertThat(result.changed()).isEmpty();
        assertThat(result.links()).containsExactly("link");
        assertThat(names(file.getParent())).as("no remains").containsExactly("bkp_1.zip");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file.getParent()))).isEqualTo("rwx------");
        archive.verify(result.sha256(), NONE);
        var target = directory.resolve("restored");
        archive.extract(target, NONE);
        assertThat(names(target)).containsExactly("logs", "world", "world/empty", "world/level.dat", "world/region", "world/region/r.0.0.mca");
        assertThat(target.resolve("world/level.dat")).hasContent("level");
        assertThat(Files.getLastModifiedTime(target.resolve("world/level.dat"))).isEqualTo(modified);
    }

    @Test
    void reportsFilesThatKeepChanging() throws Exception {
        write("plugins/data.db", "0");
        write("plugins/old.db", "0");
        Files.setLastModifiedTime(server.resolve("plugins/old.db"), FileTime.from(Instant.now().minus(Duration.ofHours(1))));
        var round = new AtomicInteger();
        // Runs before each block is written, that is between the first look at a file and the last.
        var result = new BackupArchive(file).write(server, List.of("world/**", "logs/**"), 1, () -> {
            Files.writeString(server.resolve("plugins/data.db"), "x".repeat(round.incrementAndGet()), StandardOpenOption.APPEND);
            Files.writeString(server.resolve("plugins/old.db"), "x".repeat(round.get()), StandardOpenOption.APPEND);
        });
        assertThat(result.changed()).contains("plugins/data.db");
        assertThat(result.files()).isEqualTo(2);
    }

    @Test
    void filesThatDisappearAreNoProblem() throws Exception {
        write("a/1.tmp", "1");
        write("a/2.tmp", "2");
        var result = new BackupArchive(file).write(server, List.of("world/**", "logs/**"), 1, () -> {
            Files.deleteIfExists(server.resolve("a/1.tmp"));
            Files.deleteIfExists(server.resolve("a/2.tmp"));
        });
        assertThat(result.files()).isZero();
        new BackupArchive(file).verify(result.sha256(), NONE);
    }

    @Test
    void leavesNothingBehindWhenItIsStoppedOrTheDiskIsFull() {
        var calls = new AtomicInteger();
        assertThatThrownBy(() -> new BackupArchive(file).write(server, List.of(), 1, () -> {
            if (calls.incrementAndGet() > 5) {
                throw AetherException.conflict("stopped");
            }
        })).hasMessage("stopped");
        assertThat(file.getParent()).isEmptyDirectory();
        assertThatThrownBy(() -> new BackupArchive(file).write(server, List.of(), Long.MAX_VALUE, NONE)).hasMessageContaining("Not enough disk space");
        assertThat(file.getParent()).isEmptyDirectory();
    }

    @Test
    void refusesDamagedArchives() throws Exception {
        var archive = new BackupArchive(file);
        var result = archive.write(server, List.of(), 1, NONE);
        var data = Files.readAllBytes(file);
        data[data.length / 2] ^= 1;
        Files.write(file, data);
        assertThatThrownBy(() -> archive.verify(result.sha256(), NONE)).hasMessageContaining("damaged");
        Files.delete(file);
        assertThatThrownBy(() -> archive.verify(result.sha256(), NONE)).hasMessageContaining("does not exist");
    }

    @Test
    void neverWritesOutsideTheTarget() throws Exception {
        Files.createDirectories(file.getParent());
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("../escaped.txt"));
            zip.write(1);
        }
        assertThatThrownBy(() -> new BackupArchive(file).extract(directory.resolve("restored"), NONE)).hasMessageContaining("leaves its directory");
        assertThat(directory.resolve("escaped.txt")).doesNotExist();
    }

    @Test
    void keepsWhatTheBackupLeftOut() throws Exception {
        write("logs/old/1.log", "1");
        write("other.txt", "other");
        var restored = Files.createDirectories(directory.resolve("restored/logs"));
        Files.writeString(restored.resolve("latest.log"), "restored");
        BackupArchive.carryOver(server, directory.resolve("restored"), List.of("logs/**"));
        assertThat(names(directory.resolve("restored"))).containsExactly("logs", "logs/latest.log", "logs/old", "logs/old/1.log");
        assertThat(restored.resolve("latest.log")).hasContent("restored");
    }
}
