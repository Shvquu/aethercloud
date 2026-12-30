package cloud.aether.sdk;

import cloud.aether.api.model.ApiError;
import cloud.aether.common.util.Json;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

/** HTTP calls with failover between the controllers of one installation. */
final class Transport {
    /** Values of a newer controller become null instead of failing the whole answer. */
    static final JsonMapper JSON = Json.configure(JsonMapper.builder()).enable(EnumFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL).build();

    private final HttpClient http;
    private final List<URI> controllers;
    private final Duration timeout;
    private final String userAgent;
    private volatile String token;
    /** Index of the controller that answered last. */
    private volatile int current;

    Transport(HttpClient http, List<URI> controllers, String token, Duration timeout, String userAgent) {
        this.http = http;
        this.controllers = controllers;
        this.token = token;
        this.timeout = timeout;
        this.userAgent = userAgent;
    }

    void token(String value) {
        token = value;
    }

    // ---- paths ---------------------------------------------------------------------------------------------------

    static String encode(String segment) {
        if (segment == null || segment.isBlank()) {
            throw new IllegalArgumentException("An id or name is required");
        }
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** Builds a query string; null values are left out. */
    static String query(Object... pairs) {
        var query = new java.util.StringJoiner("&", "?", "").setEmptyValue("");
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                query.add(pairs[i] + "=" + URLEncoder.encode(pairs[i + 1].toString(), StandardCharsets.UTF_8));
            }
        }
        return query.toString();
    }

    // ---- calls ---------------------------------------------------------------------------------------------------

    static JavaType type(Class<?> type) {
        return JSON.getTypeFactory().constructType(type);
    }

    static JavaType listOf(Class<?> element) {
        return JSON.getTypeFactory().constructCollectionType(List.class, element);
    }

    <T> CompletableFuture<T> get(String path, Class<T> type) {
        return call("GET", path, null, type(type));
    }

    <T> CompletableFuture<List<T>> list(String path, Class<T> element) {
        return call("GET", path, null, listOf(element));
    }

    <T> CompletableFuture<T> send(String method, String path, Object body, Class<T> type) {
        return call(method, path, body, type(type));
    }

    CompletableFuture<Void> run(String method, String path, Object body) {
        return call(method, path, body, type(Void.class));
    }

    <T> CompletableFuture<T> call(String method, String path, Object body, JavaType type) {
        var publisher = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body));
        return exchange(method, path, publisher, body == null ? null : "application/json", timeout, HttpResponse.BodyHandlers.ofByteArray())
            .thenApply(response -> decode(response.body(), type));
    }

    CompletableFuture<String> text(String path) {
        return exchange("GET", path, HttpRequest.BodyPublishers.noBody(), null, timeout, HttpResponse.BodyHandlers.ofByteArray())
            .thenApply(response -> new String(response.body(), StandardCharsets.UTF_8));
    }

    <T> CompletableFuture<T> upload(String path, Path file, String contentType, Class<T> type) {
        try {
            return exchange("POST", path, HttpRequest.BodyPublishers.ofFile(file), contentType, Duration.ofMinutes(30), HttpResponse.BodyHandlers.ofByteArray())
                .thenApply(response -> decode(response.body(), type(type)));
        } catch (FileNotFoundException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    CompletableFuture<Path> download(String path, Path target) {
        HttpResponse.BodyHandler<Object> handler = info -> info.statusCode() < 300
            ? HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofFile(target), p -> (Object) p)
            : HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofByteArray(), b -> (Object) b);
        return exchange("GET", path, HttpRequest.BodyPublishers.noBody(), null, Duration.ofMinutes(30), handler).thenApply(r -> target);
    }

    @SuppressWarnings("unchecked")
    private static <T> T decode(byte[] body, JavaType type) {
        if (body.length == 0 || type.hasRawClass(Void.class)) {
            return null;
        }
        try {
            return (T) JSON.readValue(body, type);
        } catch (JacksonException e) {
            throw new AetherApiException(0, "INVALID_RESPONSE", "The server did not answer like an AETHER controller", List.of(), null, e);
        }
    }

    private <B> CompletableFuture<HttpResponse<B>> exchange(String method, String path, HttpRequest.BodyPublisher body, String contentType, Duration limit,
                                                            HttpResponse.BodyHandler<B> handler) {
        return attempt(method, path, body, contentType, limit, handler, current, controllers.size());
    }

    private <B> CompletableFuture<HttpResponse<B>> attempt(String method, String path, HttpRequest.BodyPublisher body, String contentType, Duration limit,
                                                           HttpResponse.BodyHandler<B> handler, int index, int remaining) {
        var request = request(controllers.get(index).resolve("/api/v1" + path)).method(method, body).timeout(limit);
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        return http.sendAsync(request.build(), handler).handle((response, error) -> {
            if (error != null) {
                var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                if (remaining > 1 && mayRetry(method, cause)) {
                    return next(method, path, body, contentType, limit, handler, index, remaining);
                }
                return CompletableFuture.<HttpResponse<B>>failedFuture(unreachable(cause, index));
            }
            if (response.statusCode() < 300) {
                current = index;
                return CompletableFuture.completedFuture(response);
            }
            var failure = failure(response);
            // A standby controller has not touched the request, so repeating it elsewhere is safe for every method.
            if (failure.code().equals("NOT_LEADER") && remaining > 1) {
                return next(method, path, body, contentType, limit, handler, index, remaining);
            }
            return CompletableFuture.<HttpResponse<B>>failedFuture(failure);
        }).thenCompose(f -> f);
    }

    private <B> CompletableFuture<HttpResponse<B>> next(String method, String path, HttpRequest.BodyPublisher body, String contentType, Duration limit,
                                                        HttpResponse.BodyHandler<B> handler, int index, int remaining) {
        return attempt(method, path, body, contentType, limit, handler, (index + 1) % controllers.size(), remaining - 1);
    }

    /** Changes are only repeated when the request cannot have arrived. */
    private static boolean mayRetry(String method, Throwable cause) {
        return cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException || method.equals("GET") && cause instanceof IOException;
    }

    private AetherApiException unreachable(Throwable cause, int index) {
        var all = controllers.stream().map(URI::toString).collect(Collectors.joining(", "));
        if (cause instanceof HttpTimeoutException && !(cause instanceof HttpConnectTimeoutException)) {
            return new AetherApiException(0, "TIMEOUT", controllers.get(index) + " did not answer in time", List.of(), null, cause);
        }
        var reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        return new AetherApiException(0, "UNREACHABLE", "Cannot reach " + all + ": " + reason, List.of(), null, cause);
    }

    private static AetherApiException failure(HttpResponse<?> response) {
        ApiError error = null;
        try {
            if (response.body() instanceof byte[] bytes) {
                error = JSON.readValue(bytes, ApiError.class);
            }
        } catch (JacksonException e) {
            // Something in front of the controller answered, for example a reverse proxy.
        }
        if (error == null || error.code() == null) {
            return new AetherApiException(response.statusCode(), "HTTP_" + response.statusCode(), response.uri().getHost() + " answered with status "
                + response.statusCode(), List.of(), null, null);
        }
        return new AetherApiException(response.statusCode(), error.code(), error.message(), error.details(), error.requestId(), null);
    }

    private HttpRequest.Builder request(URI uri) {
        var request = HttpRequest.newBuilder(uri).header("User-Agent", userAgent).header("Accept", "application/json, */*;q=0.5");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request;
    }

    CompletableFuture<WebSocket> webSocket(int attempt, WebSocket.Listener listener) {
        var base = controllers.get(Math.floorMod(current + attempt, controllers.size()));
        var uri = URI.create(base.toString().replaceFirst("^http", "ws")).resolve("/api/v1/ws");
        var builder = http.newWebSocketBuilder().connectTimeout(timeout).header("User-Agent", userAgent);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder.buildAsync(uri, listener);
    }

    static Map<String, Object> body(Object... pairs) {
        var body = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                body.put((String) pairs[i], pairs[i + 1]);
            }
        }
        return body;
    }
}
