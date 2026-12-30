package cloud.aether.common;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** An expected failure with a stable {@link ErrorCode} and a message that is safe to show to operators. */
public class AetherException extends RuntimeException {
    private final ErrorCode code;

    public AetherException(ErrorCode code, String message) {
        this(code, message, null);
    }

    public AetherException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }

    public static AetherException notFound(String type, String id) {
        return new AetherException(ErrorCode.NOT_FOUND, type + " '" + id + "' does not exist");
    }

    public static AetherException invalid(String message) {
        return new AetherException(ErrorCode.INVALID_REQUEST, message);
    }

    public static AetherException conflict(String message) {
        return new AetherException(ErrorCode.CONFLICT, message);
    }

    /** Strips the wrappers added by futures and executors. */
    public static Throwable unwrap(Throwable error) {
        var current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    /** Human-readable text of the root failure. */
    public static String describe(Throwable error) {
        var cause = unwrap(error);
        return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
    }
}
