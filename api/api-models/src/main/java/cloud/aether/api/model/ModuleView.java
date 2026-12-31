package cloud.aether.api.model;

import tools.jackson.databind.JsonNode;

/**
 * @param state  INSTALLED, ENABLED or FAILED
 * @param config current configuration with secrets masked
 */
public record ModuleView(String id, String name, String version, String description, String state, String error, JsonNode config) {
}
