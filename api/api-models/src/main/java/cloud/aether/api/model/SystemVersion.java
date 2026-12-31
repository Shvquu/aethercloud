package cloud.aether.api.model;

import java.util.List;

public record SystemVersion(String version, String api, int protocolMin, int protocolMax, List<String> minecraftVersions) {
}
