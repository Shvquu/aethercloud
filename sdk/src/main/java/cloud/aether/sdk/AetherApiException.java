package cloud.aether.sdk;

import java.util.List;

/** The controller rejected a request, or no controller could be reached ({@link #status()} is 0 then). */
public final class AetherApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final List<String> details;
    private final String requestId;

    AetherApiException(int status, String code, String message, List<String> details, String requestId, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
        this.details = details == null ? List.of() : List.copyOf(details);
        this.requestId = requestId;
    }

    /** HTTP status, or 0 without an answer. */
    public int status() {
        return status;
    }

    /** Stable code such as {@code NOT_FOUND}, {@code FORBIDDEN} or {@code CONFLICT}. */
    public String code() {
        return code;
    }

    public List<String> details() {
        return details;
    }

    /** Identifies the request in the controller log. */
    public String requestId() {
        return requestId;
    }
}
