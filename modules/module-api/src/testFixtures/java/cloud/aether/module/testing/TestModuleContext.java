package cloud.aether.module.testing;

import cloud.aether.api.GroupAPI;
import cloud.aether.api.PlayerAPI;
import cloud.aether.api.ServerAPI;
import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.CloudEvent;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.ProxyEndpoint;
import cloud.aether.api.model.RootView;
import cloud.aether.api.model.SystemStatistics;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Json;
import cloud.aether.module.Cloud;
import cloud.aether.module.Documents;
import cloud.aether.module.ModuleContext;
import cloud.aether.module.ModuleRequest;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.ToDoubleBiFunction;

/**
 * A stand-in for the controller in unit tests of modules. Everything is in memory, the test decides what the network looks
 * like, and nothing happens on its own: {@link #emit} delivers events, {@link #run} runs a repeated task once, and
 * {@link #call} calls a route.
 */
public final class TestModuleContext implements ModuleContext {
    /** A registered endpoint. */
    private record Route(String method, String path, String permission, RouteHandler handler) {
    }

    /** What {@link Cloud#proxies} returns for the group {@code Proxy}. */
    public final List<ProxyEndpoint> proxies = new CopyOnWriteArrayList<>();
    /** Documents by collection and key. */
    public final Map<String, Map<String, JsonNode>> stored = new ConcurrentHashMap<>();
    /** Messages of the open alerts by rule. */
    public final Map<String, String> alerts = new ConcurrentHashMap<>();
    /** Published events, each as name and JSON data. */
    public final List<String> events = new CopyOnWriteArrayList<>();
    /** Commands to instances, such as {@code stop Lobby-1}. */
    public final List<String> commands = new CopyOnWriteArrayList<>();
    /** What {@link #playerAPI}, {@link #serverAPI} and {@link #groupAPI} return: stand-ins of the test, for example mocks. */
    public PlayerAPI players;
    public ServerAPI servers;
    public GroupAPI groups;
    private final JsonNode config;
    private final List<Consumer<CloudEvent>> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Runnable> tasks = new ConcurrentHashMap<>();
    private final List<Route> routes = new CopyOnWriteArrayList<>();

    public TestModuleContext(String config) {
        this.config = Json.mapper().readTree(config);
    }

    /** Delivers an event to the module. */
    public void emit(String type, Object data) {
        var event = new CloudEvent("evt_test", type, Instant.now(), "test", Json.tree(data));
        listeners.forEach(l -> l.accept(event));
    }

    /** Runs a repeated task once. */
    public void run(String task) {
        var found = tasks.get(task);
        if (found == null) {
            throw new AssertionError("No task " + task + ", only " + tasks.keySet());
        }
        found.run();
    }

    /** Calls a route by the path it was registered with. */
    public Object call(String method, String path, Map<String, String> variables, Object body) throws Exception {
        var route = routes.stream().filter(r -> r.method.equals(method) && r.path.equals(path)).findFirst()
            .orElseThrow(() -> new AssertionError("No route " + method + " " + path));
        return route.handler.handle(new ModuleRequest("tester", variables, Map.of(), body == null ? null : Json.tree(body)));
    }

    public static ProxyEndpoint proxy(String name, String address, int port) {
        return new ProxyEndpoint("ins_" + name, name, "Proxy", "root-of-" + name, null, null, null, 0, address, port, 0, 100, 0);
    }

    @Override
    public JsonNode config() {
        return config;
    }

    @Override
    public <T> T config(Class<T> type) {
        return Json.mapper().treeToValue(config, type);
    }

    @Override
    public Documents documents(String collection) {
        var data = stored.computeIfAbsent(collection, c -> new TreeMap<>());
        return new Documents() {
            @Override
            public Map<String, JsonNode> all() {
                return new TreeMap<>(data);
            }

            @Override
            public void save(String key, Object value) {
                data.put(key, Json.tree(value));
            }

            @Override
            public boolean delete(String key) {
                return data.remove(key) != null;
            }

            @Override
            public void trim(int count) {
                var keys = new ArrayList<>(data.keySet());
                keys.subList(0, Math.max(0, keys.size() - count)).forEach(data::remove);
            }
        };
    }

    @Override
    public String encrypt(String plaintext) {
        return "sealed:" + Base64.getEncoder().encodeToString(plaintext.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Override
    public String decrypt(String sealed) {
        return new String(Base64.getDecoder().decode(sealed.substring("sealed:".length())), java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public void publish(String name, String permission, Object data) {
        events.add(name + " " + Json.write(data));
    }

    @Override
    public void alert(String rule, AlertView.Severity severity, String subject, String message) {
        alerts.put(rule, message);
    }

    @Override
    public void resolveAlert(String rule, String subject) {
        alerts.remove(rule);
    }

    @Override
    public PlayerAPI playerAPI() {
        return given(players, "players");
    }

    @Override
    public ServerAPI serverAPI() {
        return given(servers, "servers");
    }

    @Override
    public GroupAPI groupAPI() {
        return given(groups, "groups");
    }

    private static <T> T given(T value, String field) {
        if (value == null) {
            throw new AssertionError("The test has to set the field " + field + " of TestModuleContext first");
        }
        return value;
    }

    @Override
    public Cloud cloud() {
        return new Network();
    }

    private final class Network implements Cloud {
        @Override
        public List<ProxyEndpoint> proxies(String group) {
            if (!group.equals("Proxy")) {
                throw AetherException.notFound("Group", group);
            }
            return List.copyOf(proxies);
        }

        @Override
        public List<RootView> roots() {
            return List.of();
        }

        @Override
        public List<GroupSpec> groups() {
            return List.of();
        }

        @Override
        public List<InstanceView> instances() {
            return List.of();
        }

        @Override
        public List<PlayerView> players() {
            return List.of();
        }

        @Override
        public SystemStatistics statistics() {
            throw new UnsupportedOperationException("Not part of the test context");
        }

        @Override
        public InstanceView create(String group) {
            commands.add("create " + group);
            return null;
        }

        @Override
        public void start(String instance) {
            commands.add("start " + instance);
        }

        @Override
        public void stop(String instance) {
            commands.add("stop " + instance);
        }

        @Override
        public void restart(String instance) {
            commands.add("restart " + instance);
        }

        @Override
        public void command(String instance, String line) {
            commands.add("command " + instance + " " + line);
        }
    }

    @Override
    public void route(String method, String path, String permission, RouteHandler handler) {
        routes.add(new Route(method, path, permission, handler));
    }

    @Override
    public void onEvent(Consumer<CloudEvent> handler) {
        listeners.add(handler);
    }

    @Override
    public void repeat(String name, Duration delay, Runnable task) {
        tasks.put(name, task);
    }

    @Override
    public void scheduler(ToDoubleBiFunction<GroupSpec, RootView> scorer) {
    }

    @Override
    public void proxyStrategy(String name, BiFunction<List<ProxyEndpoint>, ClientOrigin, List<ProxyEndpoint>> strategy) {
    }
}
