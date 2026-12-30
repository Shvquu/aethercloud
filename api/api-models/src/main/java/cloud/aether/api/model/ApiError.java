package cloud.aether.api.model;

import java.util.List;

/** Body of every failed request. {@code requestId} matches the controller log. */
public record ApiError(String code, String message, List<String> details, String requestId) {
}
