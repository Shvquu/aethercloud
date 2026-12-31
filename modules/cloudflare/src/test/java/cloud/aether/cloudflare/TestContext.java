package cloud.aether.cloudflare;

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
import tools.jackson.databind.JsonNode;

import java.time.Duration;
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

/** The controller as far as the module needs it, with everything in memory and a network the test controls. */
final class TestContext implements ModuleContext {
    final JsonNode config;
    final List<ProxyEndpoint> proxies = new CopyOnWriteArrayList<>();
    final Map<String, Map<String, JsonNode>> stored = new ConcurrentHashMap<>();
    final Map<String, String> alerts = new ConcurrentHashMap<>();
    final List<String> events = new CopyOnWriteArrayList<>();

    TestContext(String config) {
        this.config = Json.mapper().readTree(config);
    }

    static ProxyEndpoint proxy(String name, String address, int port) {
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
            throw new UnsupportedOperationException();
        }

        @Override
        public InstanceView create(String group) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void start(String instance) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void stop(String instance) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void restart(String instance) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void command(String instance, String line) {
            throw new UnsupportedOperationException();
        }
    }

    // The unit tests call the parts of the module directly; routes and timers are covered with the real controller in tests/e2e.

    @Override
    public void route(String method, String path, String permission, RouteHandler handler) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void onEvent(Consumer<CloudEvent> handler) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void repeat(String name, Duration delay, Runnable task) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void scheduler(ToDoubleBiFunction<GroupSpec, RootView> scorer) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void proxyStrategy(String name, BiFunction<List<ProxyEndpoint>, ClientOrigin, List<ProxyEndpoint>> strategy) {
        throw new UnsupportedOperationException();
    }
}
