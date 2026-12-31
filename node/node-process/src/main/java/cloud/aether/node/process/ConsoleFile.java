package cloud.aether.node.process;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Console output of a managed process. The process writes directly to the file, so output is complete even while the agent
 * restarts; the agent only reads.
 */
public final class ConsoleFile {
    private static final Logger LOG = LoggerFactory.getLogger(ConsoleFile.class);
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final int MAX_LINE = 4096;
    private static final int TAIL_WINDOW = 1024 * 1024;

    private final Path file;
    private final long rotateAt;
    private long position;

    public ConsoleFile(Path file, long rotateAt) {
        this.file = file;
        this.rotateAt = rotateAt;
    }

    public Path path() {
        return file;
    }

    /** Last lines of the output. */
    public List<String> tail(int lines) {
        try (var in = new RandomAccessFile(file.toFile(), "r")) {
            long start = Math.max(0, in.length() - TAIL_WINDOW);
            in.seek(start);
            var data = new byte[(int) Math.min(TAIL_WINDOW, in.length() - start)];
            in.readFully(data);
            var all = clean(new String(data, StandardCharsets.UTF_8).split("\r?\n"));
            if (start > 0 && !all.isEmpty()) {
                all.removeFirst(); // Most likely cut off.
            }
            return List.copyOf(all.subList(Math.max(0, all.size() - lines), all.size()));
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Where output continues; for {@link #since}. */
    public long end() {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    /** Lines written after {@code position}, without moving the position of {@link #readNew}. */
    public List<String> since(long position) {
        try (var in = new RandomAccessFile(file.toFile(), "r")) {
            // A shorter file was rotated.
            long start = Math.max(in.length() < position ? 0 : position, in.length() - TAIL_WINDOW);
            in.seek(start);
            var data = new byte[(int) (in.length() - start)];
            in.readFully(data);
            return clean(new String(data, StandardCharsets.UTF_8).split("\r?\n"));
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Lets {@link #readNew} start with output written from now on. */
    public synchronized void skipToEnd() {
        try {
            position = Files.size(file);
        } catch (IOException e) {
            position = 0;
        }
    }

    /** Complete lines written since the last call. */
    public synchronized List<String> readNew() {
        try (var in = new RandomAccessFile(file.toFile(), "r")) {
            if (in.length() < position) {
                position = 0; // Truncated by a restart or rotation.
                    }
            int available = (int) Math.min(TAIL_WINDOW, in.length() - position);
            if (available == 0) {
                return List.of();
            }
            in.seek(position);
            var data = new byte[available];
            in.readFully(data);
            // Stop at a line break, so that no multi-byte character is split.
            int end = available;
            while (end > 0 && data[end - 1] != '\n') {
                end--;
            }
            if (end == 0) {
                if (available < TAIL_WINDOW) {
                    return List.of();
                }
                end = available;
            }
            position += end;
            return clean(new String(data, 0, end, StandardCharsets.UTF_8).split("\r?\n"));
        } catch (IOException e) {
            return List.of();
        }
    }

    private static List<String> clean(String[] lines) {
        var result = new ArrayList<String>(lines.length);
        for (var line : lines) {
            var plain = ANSI.matcher(line).replaceAll("");
            if (!plain.isBlank()) {
                result.add(plain.length() > MAX_LINE ? plain.substring(0, MAX_LINE) + "..." : plain);
            }
        }
        return result;
    }

    /** Keeps one older generation when the file has grown too large. The process keeps appending to the emptied file. */
    public synchronized void rotateIfNeeded() {
        try {
            if (Files.exists(file) && Files.size(file) > rotateAt) {
                Files.copy(file, file.resolveSibling(file.getFileName() + ".1"), StandardCopyOption.REPLACE_EXISTING);
                try (var out = new RandomAccessFile(file.toFile(), "rw")) {
                    out.setLength(0);
                }
                position = 0;
                    }
        } catch (IOException e) {
            LOG.warn("Cannot rotate {}: {}", file, e.getMessage());
        }
    }
}
