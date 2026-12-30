package cloud.aether.protocol;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import tools.jackson.databind.JsonNode;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/** Routes incoming messages to typed handlers. {@code C} is the caller's view of the connection. */
public final class Dispatcher<C> {
    private final Map<String, BiFunction<C, JsonNode, Object>> requests = new ConcurrentHashMap<>();
    private final Map<String, BiConsumer<C, JsonNode>> events = new ConcurrentHashMap<>();

    /** Registers a request handler. It runs on a virtual thread and may block. */
    public <T> Dispatcher<C> onRequest(Class<T> type, BiFunction<C, T, Object> handler) {
        requests.put(Messages.nameOf(type), (context, body) -> handler.apply(context, Json.mapper().treeToValue(body, type)));
        return this;
    }

    /** Registers an event handler. Events of one connection are handled in order, so handlers should be quick. */
    public <T> Dispatcher<C> onEvent(Class<T> type, BiConsumer<C, T> handler) {
        events.put(Messages.nameOf(type), (context, body) -> handler.accept(context, Json.mapper().treeToValue(body, type)));
        return this;
    }

    Object request(C context, String type, JsonNode body) {
        var handler = requests.get(type);
        if (handler == null) {
            throw new AetherException(ErrorCode.UNSUPPORTED, "Request '" + type + "' is not supported by this version");
        }
        return handler.apply(context, body);
    }

    /** Returns false for events this version does not know. */
    boolean event(C context, String type, JsonNode body) {
        var handler = events.get(type);
        if (handler == null) {
            return false;
        }
        handler.accept(context, body);
        return true;
    }
}
