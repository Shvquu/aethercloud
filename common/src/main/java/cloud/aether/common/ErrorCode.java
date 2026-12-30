package cloud.aether.common;

/** Stable, machine-readable error categories shared by the REST API, the wire protocol and the CLI. */
public enum ErrorCode {
    INVALID_REQUEST(400),
    UNAUTHENTICATED(401),
    FORBIDDEN(403),
    NOT_FOUND(404),
    CONFLICT(409),
    UNSUPPORTED(422),
    RATE_LIMITED(429),
    INTERNAL(500),
    UPSTREAM_FAILED(502),
    NODE_UNAVAILABLE(503),
    NOT_LEADER(503),
    NO_CAPACITY(503),
    TIMEOUT(504);

    private final int httpStatus;

    ErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }

    /** Resolves a code sent by a newer peer; unknown codes degrade to {@link #INTERNAL}. */
    public static ErrorCode parse(String value) {
        for (var code : values()) {
            if (code.name().equals(value)) {
                return code;
            }
        }
        return INTERNAL;
    }
}
