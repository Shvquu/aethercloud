package cloud.aether.cli;

import cloud.aether.common.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;

/**
 * Settings of the command line client, readable only by their owner because they contain the token.
 *
 * @param urls          controllers of the installation
 * @param token         session or API token
 * @param caCertificate PEM file with the certificates to trust, for a private certificate
 */
record CliConfig(List<String> urls, String token, String caCertificate) {
    CliConfig {
        urls = urls == null ? List.of() : List.copyOf(urls);
    }

    static Path defaultFile(Map<String, String> env) {
        var windows = env.get("APPDATA");
        if (windows != null) {
            return Path.of(windows, "aether", "cli.json");
        }
        var base = env.get("XDG_CONFIG_HOME");
        return (base == null || base.isBlank() ? Path.of(System.getProperty("user.home"), ".config") : Path.of(base)).resolve("aether/cli.json");
    }

    static CliConfig load(Path file) {
        try {
            return Files.exists(file) ? Json.read(Files.readString(file), CliConfig.class) : new CliConfig(null, null, null);
        } catch (IOException | RuntimeException e) {
            throw new CliException(CliException.USAGE, "Cannot read " + file + ": " + e.getMessage());
        }
    }

    void save(Path file) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            var temporary = file.resolveSibling(file.getFileName() + ".tmp");
            Files.deleteIfExists(temporary);
            if (Files.getFileStore(file.toAbsolutePath().getParent()).supportsFileAttributeView("posix")) {
                Files.createFile(temporary, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            }
            Files.writeString(temporary, Json.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(this) + "\n");
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new CliException(CliException.FAILED, "Cannot write " + file + ": " + e.getMessage());
        }
    }

    CliConfig withToken(String value) {
        return new CliConfig(urls, value, caCertificate);
    }

    CliConfig withUrls(List<String> value) {
        return new CliConfig(value, token, caCertificate);
    }

    CliConfig withCaCertificate(String value) {
        return new CliConfig(urls, token, value);
    }
}
