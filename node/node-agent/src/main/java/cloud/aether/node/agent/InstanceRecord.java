package cloud.aether.node.agent;

import cloud.aether.api.model.InstanceState;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.protocol.message.NodeMessages.StartInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** What the agent must remember about an instance to manage it again after a restart. Readable for the service user only. */
record InstanceRecord(StartInstance spec, String token, InstanceState state, long pid, Instant processStartedAt) {
    private static final Logger LOG = LoggerFactory.getLogger(InstanceRecord.class);

    @Override
    public String toString() {
        return "InstanceRecord[" + spec.name() + ", " + state + "]";
    }

    void save(Path directory) throws IOException {
        Files.createDirectories(directory);
        var part = directory.resolve(spec.instanceId() + ".part");
        Files.deleteIfExists(part);
        SecretBox.writePrivate(part, Json.write(this));
        Files.move(part, file(directory, spec.instanceId()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static Path file(Path directory, String instanceId) {
        return directory.resolve(instanceId + ".json");
    }

    static List<InstanceRecord> loadAll(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        var records = new ArrayList<InstanceRecord>();
        try (var files = Files.list(directory)) {
            for (var file : files.filter(f -> f.toString().endsWith(".json")).toList()) {
                try {
                    records.add(Json.read(Files.readString(file), InstanceRecord.class));
                } catch (JacksonException e) {
                    LOG.error("Ignored the damaged record {}", file);
                }
            }
        }
        return records;
    }
}
