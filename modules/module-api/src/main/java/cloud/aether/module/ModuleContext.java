package cloud.aether.module;

import cloud.aether.api.GroupAPI;
import cloud.aether.api.PlayerAPI;
import cloud.aether.api.ServerAPI;
import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.CloudEvent;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.ProxyEndpoint;
import cloud.aether.api.model.RootView;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.ToDoubleBiFunction;

/** What the controller offers to an enabled module. Instances are only valid until the module is disabled. */
public interface ModuleContext {
    /** The module's configuration as a JSON object. */
    JsonNode config();

    /** Reads the configuration into a type. */
    <T> T config(Class<T> type);

    Cloud cloud();

    /** Players of the network. A module has every permission. */
    default PlayerAPI playerAPI() {
        throw new UnsupportedOperationException("This implementation has no PlayerAPI");
    }

    /** Servers and proxies of the network. */
    default ServerAPI serverAPI() {
        throw new UnsupportedOperationException("This implementation has no ServerAPI");
    }

    /** Server groups and proxy groups with every setting. */
    default GroupAPI groupAPI() {
        throw new UnsupportedOperationException("This implementation has no GroupAPI");
    }

    /** Persistent storage of the module. */
    Documents documents(String collection);

    /** Encrypts a secret with the controller's master key before the module stores it. */
    String encrypt(String plaintext);

    String decrypt(String sealed);

    /**
     * Adds a REST endpoint below {@code /api/v1/modules/<id>/api}.
     *
     * @param path       segments; {@code {name}} matches one segment
     * @param permission required permission, declared in the descriptor
     */
    void route(String method, String path, String permission, RouteHandler handler);

    /** Receives infrastructure events in order. */
    void onEvent(Consumer<CloudEvent> handler);

    /** Publishes an event of type {@code <id>.<name>} to WebSocket clients that hold {@code permission}. */
    void publish(String name, String permission, Object data);

    /** Runs {@code task} repeatedly with a pause of {@code delay} between runs. Runs never overlap and may block. */
    void repeat(String name, Duration delay, Runnable task);

    /** Influences placement: returns a preference between 0 and 1 for running an instance of a group on a root. */
    void scheduler(ToDoubleBiFunction<GroupSpec, RootView> scorer);

    /**
     * Adds a strategy that decides which proxies get new players, next to the built-in ones. Proxy groups use it as
     * {@code routing.strategy}. The function gets the usable proxies and returns them ordered, best first.
     */
    void proxyStrategy(String name, BiFunction<List<ProxyEndpoint>, ClientOrigin, List<ProxyEndpoint>> strategy);

    /** Opens an alert unless the same rule already has one for the subject. The rule is shown as {@code <id>.<rule>}. */
    void alert(String rule, AlertView.Severity severity, String subject, String message);

    void resolveAlert(String rule, String subject);

    /** Handles a request; the returned object becomes the JSON response. Runs on a virtual thread and may block. */
    @FunctionalInterface
    interface RouteHandler {
        Object handle(ModuleRequest request) throws Exception;
    }
}
