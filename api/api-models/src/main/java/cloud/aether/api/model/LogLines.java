package cloud.aether.api.model;

import java.util.List;

public record LogLines(String instanceId, List<String> lines) {
}
