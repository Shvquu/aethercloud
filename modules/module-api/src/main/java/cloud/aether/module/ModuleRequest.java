package cloud.aether.module;

import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * A call of a module route.
 *
 * @param user      name of the authenticated caller, for logs
 * @param variables values of the path's placeholders
 * @param body      JSON body, or null
 */
public record ModuleRequest(String user, Map<String, String> variables, Map<String, String> query, JsonNode body) {
}
