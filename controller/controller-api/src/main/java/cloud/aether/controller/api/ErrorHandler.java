package cloud.aether.controller.api;

import cloud.aether.api.model.ApiError;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.exc.MismatchedInputException;

import java.util.List;
import java.util.stream.Collectors;

/** Turns failures into {@link ApiError}. Unexpected ones are logged in full and reported without internals. */
@RestControllerAdvice
class ErrorHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ErrorHandler.class);

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException e, HttpServletRequest request) {
        var message = "The request body is missing or not valid JSON";
        if (e.getCause() instanceof MismatchedInputException mismatch) {
            var path = mismatch.getPath().stream().map(r -> r.getPropertyName() == null ? "[" + r.getIndex() + "]" : r.getPropertyName())
                .collect(Collectors.joining("."));
            message = "Invalid value" + (path.isEmpty() ? " in the request body" : " for '" + path + "'");
        } else if (rootCause(e) instanceof AetherException known) {
            message = known.getMessage();
        }
        return answer(ErrorCode.INVALID_REQUEST, message, request);
    }

    private static Throwable rootCause(Throwable error) {
        var current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> mismatch(MethodArgumentTypeMismatchException e, HttpServletRequest request) {
        return answer(ErrorCode.INVALID_REQUEST, "Invalid value for '" + e.getName() + "'", request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> any(Exception e, HttpServletRequest request) {
        if (AetherException.unwrap(e) instanceof AetherException known) {
            return answer(known.code(), known.getMessage(), request);
        }
        if (e instanceof ErrorResponse response) {
            var status = HttpStatus.valueOf(response.getStatusCode().value());
            var code = status == HttpStatus.NOT_FOUND ? ErrorCode.NOT_FOUND : ErrorCode.INVALID_REQUEST;
            return body(status.value(), code, status == HttpStatus.NOT_FOUND ? "There is nothing at " + request.getRequestURI() : response.getBody().getDetail(), request);
        }
        LOG.error("Request {} {} failed", request.getMethod(), request.getRequestURI(), e);
        return answer(ErrorCode.INTERNAL, "Internal error; the controller log has details for this request id", request);
    }

    private static ResponseEntity<ApiError> answer(ErrorCode code, String message, HttpServletRequest request) {
        return body(code.httpStatus(), code, message, request);
    }

    private static ResponseEntity<ApiError> body(int status, ErrorCode code, String message, HttpServletRequest request) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
            .body(new ApiError(code.name(), message, List.of(), (String) request.getAttribute(Web.REQUEST_ID)));
    }
}
