package cloud.aether.controller.api;

import cloud.aether.api.GroupAPI;
import cloud.aether.api.PlayerAPI;
import cloud.aether.api.ServerAPI;
import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.ClientOrigin;
import cloud.aether.api.model.CloudEvent;
import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.ModuleView;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.ProxyEndpoint;
import cloud.aether.api.model.RootView;
import cloud.aether.api.model.SystemStatistics;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Json;
import cloud.aether.common.util.Threads;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.database.Instance;
import cloud.aether.controller.database.ModuleRepository.ModuleRow;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.security.Principal;
import cloud.aether.module.AetherModule;
import cloud.aether.module.Cloud;
import cloud.aether.module.Documents;
import cloud.aether.module.ModuleContext;
import cloud.aether.module.ModuleDescriptor;
import cloud.aether.module.ModuleRequest;
import cloud.aether.protocol.CloudCalls;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.ToDoubleBiFunction;

/** Finds, runs and isolates controller modules. */
@Component
class ModuleHost {
    private static final Logger LOG = LoggerFactory.getLogger(ModuleHost.class);
    private static final String DESCRIPTOR = "META-INF/aether-module.json";
    private static final String MASK = "********";

    private static final class Loaded {
        final ModuleDescriptor descriptor;
        final AetherModule module;
        final URLClassLoader loader;
        Context context;
        String error;

        Loaded(ModuleDescriptor descriptor, AetherModule module, URLClassLoader loader) {
            this.descriptor = descriptor;
            this.module = module;
            this.loader = loader;
        }
    }

    private final ControllerCore core;
    private final SecretBox secrets;
    private final Path directory;
    /** Not a monitor: on Java 21 a virtual thread that waits inside one keeps its carrier thread, and all of them could end up waiting. */
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, Loaded> modules = new TreeMap<>();
    private final ExecutorService workers = Threads.virtual("aether-module");

    ModuleHost(ControllerCore core, SecretBox secrets, ControllerConfig config) {
        this.core = core;
        this.secrets = secrets;
        this.directory = Path.of(config.modulesDirectory());
    }

    /** Loads every module and enables those an administrator has enabled before. */
    void start() {
        lock.lock();
        try {
            if (!Files.isDirectory(directory)) {
                return;
            }
            try (var jars = Files.list(directory)) {
                jars.filter(j -> j.toString().endsWith(".jar")).sorted().forEach(this::load);
            } catch (IOException e) {
                LOG.error("Cannot read the module directory {}", directory, e);
            }
            for (var loaded : modules.values()) {
                if (core.modules().find(loaded.descriptor.id()).map(ModuleRow::enabled).orElse(false)) {
                    tryEnable(loaded);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private void load(Path jar) {
        URLClassLoader loader = null;
        try {
            loader = new ModuleClassLoader(jar.toUri().toURL(), ModuleHost.class.getClassLoader());
            var resource = loader.findResource(DESCRIPTOR);
            if (resource == null) {
                throw AetherException.invalid("it contains no " + DESCRIPTOR);
            }
            ModuleDescriptor descriptor;
            try (InputStream in = resource.openStream()) {
                descriptor = Json.read(new String(in.readAllBytes(), StandardCharsets.UTF_8), ModuleDescriptor.class);
            }
            check(descriptor);
            var module = (AetherModule) loader.loadClass(descriptor.main()).getDeclaredConstructor().newInstance();
            module.onLoad(descriptor);
            modules.put(descriptor.id(), new Loaded(descriptor, module, loader));
            LOG.info("Loaded module {} {}", descriptor.name(), descriptor.version());
        } catch (Exception | LinkageError e) {
            LOG.error("Cannot load module {}: {}", jar.getFileName(), AetherException.describe(e));
            closeQuietly(loader);
        }
    }

    private void check(ModuleDescriptor d) {
        if (d.id() == null || !d.id().matches("[a-z][a-z0-9-]{1,31}") || d.name() == null || d.version() == null || d.main() == null) {
            throw AetherException.invalid("its descriptor needs id, name, version and main");
        }
        if (d.apiVersion() != ModuleDescriptor.API_VERSION) {
            throw AetherException.invalid("it was built for module API " + d.apiVersion() + ", this controller offers " + ModuleDescriptor.API_VERSION);
        }
        if (modules.containsKey(d.id())) {
            throw AetherException.conflict("another module with id '" + d.id() + "' is installed");
        }
        for (var permission : d.permissions()) {
            if (!permission.startsWith("modules." + d.id() + ".") || !Permissions.isValid(permission)) {
                throw AetherException.invalid("permission '" + permission + "' must start with 'modules." + d.id() + ".'");
            }
        }
    }

    // ---- administration ------------------------------------------------------------------------------------------

    List<ModuleView> list() {
        lock.lock();
        try {
            return modules.values().stream().map(this::view).toList();
        } finally {
            lock.unlock();
        }
    }

    ModuleView get(String id) {
        lock.lock();
        try {
            return view(require(id));
        } finally {
            lock.unlock();
        }
    }

    private Loaded require(String id) {
        var loaded = modules.get(id);
        if (loaded == null) {
            throw AetherException.notFound("Module", id);
        }
        return loaded;
    }

    private ModuleView view(Loaded loaded) {
        var d = loaded.descriptor;
        var config = row(d.id()).config() instanceof ObjectNode stored ? stored.deepCopy() : JsonNodeFactory.instance.objectNode();
        d.secrets().stream().filter(config::has).forEach(key -> config.put(key, MASK));
        return new ModuleView(d.id(), d.name(), d.version(), d.description(), loaded.context != null ? "ENABLED" : loaded.error != null ? "FAILED" : "INSTALLED",
            loaded.error, config);
    }

    private ModuleRow row(String id) {
        return core.modules().find(id).orElseGet(() -> new ModuleRow(false, JsonNodeFactory.instance.objectNode()));
    }

    ModuleView setEnabled(String id, boolean enabled) {
        lock.lock();
        try {
            var loaded = require(id);
            core.modules().save(id, new ModuleRow(enabled, row(id).config()));
            if (enabled && loaded.context == null) {
                enable(loaded);
            } else if (!enabled) {
                disable(loaded);
                loaded.error = null;
            }
            return view(loaded);
        } finally {
            lock.unlock();
        }
    }

    /** Stores a new configuration and restarts the module. Masked secrets keep their stored value. */
    ModuleView configure(String id, JsonNode config) {
        lock.lock();
        try {
            var loaded = require(id);
            if (!(config instanceof ObjectNode requested)) {
                throw AetherException.invalid("The configuration must be a JSON object");
            }
            var current = row(id);
            var updated = requested.deepCopy();
            for (var key : loaded.descriptor.secrets()) {
                var value = updated.get(key);
                if (value != null && value.isString() && value.stringValue().equals(MASK)) {
                    updated.set(key, current.config().get(key));
                } else if (value != null && !value.isNull()) {
                    updated.put(key, secrets.encrypt("module." + id + "." + key, value.isString() ? value.stringValue() : value.toString()));
                }
            }
            core.modules().save(id, new ModuleRow(current.enabled(), updated));
            if (current.enabled()) {
                disable(loaded);
                enable(loaded);
            }
            return view(loaded);
        } finally {
            lock.unlock();
        }
    }

    private void tryEnable(Loaded loaded) {
        try {
            enable(loaded);
        } catch (AetherException e) {
            LOG.error("Module {} is not running: {}", loaded.descriptor.id(), e.getMessage());
        }
    }

    private void enable(Loaded loaded) {
        var context = new Context(loaded.descriptor, row(loaded.descriptor.id()).config());
        try {
            loaded.module.onEnable(context);
            loaded.context = context;
            loaded.error = null;
            LOG.info("Enabled module {}", loaded.descriptor.name());
        } catch (Exception | LinkageError e) {
            context.release();
            loaded.error = AetherException.describe(e);
            LOG.debug("Enabling {} failed", loaded.descriptor.id(), e);
            throw new AetherException(ErrorCode.CONFLICT, "Module '" + loaded.descriptor.id() + "' cannot start: " + loaded.error);
        }
    }

    private void disable(Loaded loaded) {
        if (loaded.context != null) {
            try {
                loaded.module.onDisable();
            } catch (RuntimeException | LinkageError e) {
                LOG.error("Module {} failed while it was disabled", loaded.descriptor.id(), e);
            }
            loaded.context.release();
            loaded.context = null;
            LOG.info("Disabled module {}", loaded.descriptor.name());
        }
    }

    void stop() {
        lock.lock();
        try {
            modules.values().forEach(m -> {
                disable(m);
                closeQuietly(m.loader);
            });
            modules.clear();
            workers.shutdown();
        } finally {
            lock.unlock();
        }
    }

    private static void closeQuietly(URLClassLoader loader) {
        if (loader != null) {
            try {
                loader.close();
            } catch (IOException e) {
                LOG.debug("Closing a module failed", e);
            }
        }
    }

    Collection<String> permissions() {
        lock.lock();
        try {
            return modules.values().stream().flatMap(m -> m.descriptor.permissions().stream()).toList();
        } finally {
            lock.unlock();
        }
    }

    // ---- routes --------------------------------------------------------------------------------------------------

    Object call(Principal principal, String id, String method, String path, Map<String, String> query, JsonNode body) {
        Context context;
        lock.lock();
        try {
            context = require(id).context;
        } finally {
            lock.unlock();
        }
        if (context == null) {
            throw AetherException.conflict("Module '" + id + "' is not enabled");
        }
        var segments = segments(path);
        for (var route : context.routes) {
            var variables = route.match(method, segments);
            if (variables != null) {
                principal.require(route.permission());
                try {
                    return route.handler().handle(new ModuleRequest(principal.auditName(), variables, query, body));
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new AetherException(ErrorCode.UPSTREAM_FAILED, AetherException.describe(e), e);
                }
            }
        }
        throw AetherException.notFound("Endpoint", method + " " + path);
    }

    private static List<String> segments(String path) {
        return List.of(path.replaceAll("^/+|/+$", "").split("/", -1));
    }

    private record Route(String method, List<String> pattern, String permission, ModuleContext.RouteHandler handler) {
        Map<String, String> match(String requested, List<String> path) {
            if (!method.equals(requested) || path.size() != pattern.size()) {
                return null;
            }
            var variables = new HashMap<String, String>();
            for (int i = 0; i < path.size(); i++) {
                var expected = pattern.get(i);
                if (expected.startsWith("{")) {
                    variables.put(expected.substring(1, expected.length() - 1), path.get(i));
                } else if (!expected.equals(path.get(i))) {
                    return null;
                }
            }
            return variables;
        }
    }

    // ---- context -------------------------------------------------------------------------------------------------

    private final class Context implements ModuleContext {
        private final ModuleDescriptor descriptor;
        private final JsonNode config;
        private final List<Route> routes = new CopyOnWriteArrayList<>();
        private final List<AutoCloseable> resources = new ArrayList<>();
        private final ScheduledExecutorService timer;

        Context(ModuleDescriptor descriptor, JsonNode stored) {
            this.descriptor = descriptor;
            this.timer = Threads.scheduler("aether-module-" + descriptor.id());
            var plain = stored instanceof ObjectNode object ? object.deepCopy() : JsonNodeFactory.instance.objectNode();
            for (var key : descriptor.secrets()) {
                if (plain.get(key) != null && plain.get(key).isString()) {
                    plain.put(key, secrets.decrypt("module." + descriptor.id() + "." + key, plain.get(key).stringValue()));
                }
            }
            this.config = plain;
        }

        void release() {
            routes.clear();
            timer.shutdownNow();
            resources.reversed().forEach(r -> {
                try {
                    r.close();
                } catch (Exception e) {
                    LOG.warn("Module {} did not release a resource", descriptor.id(), e);
                }
            });
            resources.clear();
        }

        @Override
        public JsonNode config() {
            return config;
        }

        @Override
        public <T> T config(Class<T> type) {
            try {
                return Json.mapper().treeToValue(config, type);
            } catch (JacksonException e) {
                throw AetherException.invalid("Invalid configuration: " + e.getOriginalMessage());
            }
        }

        @Override
        public Cloud cloud() {
            return new CoreCloud(core);
        }

        @Override
        public PlayerAPI playerAPI() {
            return calls().players();
        }

        @Override
        public ServerAPI serverAPI() {
            return calls().servers();
        }

        @Override
        public GroupAPI groupAPI() {
            return calls().groups();
        }

        private CloudCalls calls() {
            return core.api().forModule(descriptor.id());
        }

        @Override
        public Documents documents(String collection) {
            var repository = core.modules();
            return new Documents() {
                @Override
                public Map<String, JsonNode> all() {
                    return repository.documents(descriptor.id(), collection);
                }

                @Override
                public void save(String key, Object value) {
                    repository.saveDocument(descriptor.id(), collection, key, Json.tree(value));
                }

                @Override
                public boolean delete(String key) {
                    return repository.deleteDocument(descriptor.id(), collection, key);
                }

                @Override
                public void trim(int count) {
                    repository.trimDocuments(descriptor.id(), collection, count);
                }
            };
        }

        @Override
        public String encrypt(String plaintext) {
            return secrets.encrypt("module." + descriptor.id(), plaintext);
        }

        @Override
        public String decrypt(String sealed) {
            return secrets.decrypt("module." + descriptor.id(), sealed);
        }

        @Override
        public void route(String method, String path, String permission, RouteHandler handler) {
            if (!descriptor.permissions().contains(permission)) {
                throw new IllegalArgumentException("The descriptor does not declare permission '" + permission + "'");
            }
            routes.add(new Route(method.toUpperCase(Locale.ROOT), segments(path), permission, handler));
        }

        @Override
        public void onEvent(Consumer<CloudEvent> handler) {
            resources.add(core.events().subscribe("module-" + descriptor.id(), handler));
        }

        @Override
        public void publish(String name, String permission, Object data) {
            core.events().publish(descriptor.id() + "." + name, permission, data);
        }

        @Override
        public void repeat(String name, Duration delay, Runnable task) {
            resources.add(Threads.repeat(timer, workers, descriptor.id() + "/" + name, delay, task));
        }

        @Override
        public void scheduler(ToDoubleBiFunction<GroupSpec, RootView> scorer) {
            ToDoubleBiFunction<GroupSpec, Root> adapter = (group, root) -> scorer.applyAsDouble(group, core.view().root(root.id()));
            core.schedulerScorers().add(adapter);
            resources.add(() -> core.schedulerScorers().remove(adapter));
        }

        @Override
        public void proxyStrategy(String name, BiFunction<List<ProxyEndpoint>, ClientOrigin, List<ProxyEndpoint>> strategy) {
            resources.add(core.proxies().register(name, strategy::apply));
        }

        @Override
        public void alert(String rule, AlertView.Severity severity, String subject, String message) {
            core.monitoring().open(descriptor.id() + "." + rule, severity, "module", descriptor.id() + ":" + subject, subject, message);
        }

        @Override
        public void resolveAlert(String rule, String subject) {
            core.monitoring().resolve(descriptor.id() + "." + rule, descriptor.id() + ":" + subject);
        }
    }

    /** Modules bring their own libraries; only the module API, the JDK and logging come from the controller. */
    private static final class ModuleClassLoader extends URLClassLoader {
        private static final List<String> SHARED = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.", "org.slf4j.", "tools.jackson.", "com.fasterxml.jackson.annotation.",
            "cloud.aether.module.", "cloud.aether.api.", "cloud.aether.common.");

        static {
            registerAsParallelCapable();
        }

        ModuleClassLoader(URL jar, ClassLoader parent) {
            super(new URL[] {jar}, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                var loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        // Packages of a module may lie below cloud.aether.module, so its own classes win there.
                        loaded = isShared(name) && findResource(name.replace('.', '/') + ".class") == null ? getParent().loadClass(name) : findClass(name);
                    } catch (ClassNotFoundException e) {
                        if (!isShared(name)) {
                            throw new ClassNotFoundException(name + " (controller internals are not accessible to modules)");
                        }
                        throw e;
                    }
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }

        private static boolean isShared(String name) {
            return SHARED.stream().anyMatch(name::startsWith);
        }
    }

    private record CoreCloud(ControllerCore core) implements Cloud {
        @Override
        public List<RootView> roots() {
            return core.view().roots();
        }

        @Override
        public List<GroupSpec> groups() {
            var all = new ArrayList<>(core.groups().list(InstanceKind.SERVER));
            all.addAll(core.groups().list(InstanceKind.PROXY));
            return all;
        }

        @Override
        public List<InstanceView> instances() {
            var all = new ArrayList<>(core.view().instances(InstanceKind.SERVER));
            all.addAll(core.view().instances(InstanceKind.PROXY));
            return all;
        }

        @Override
        public List<ProxyEndpoint> proxies(String group) {
            return core.proxies().endpoints(group, null, ClientOrigin.UNKNOWN);
        }

        @Override
        public List<PlayerView> players() {
            return List.copyOf(core.players().online());
        }

        @Override
        public SystemStatistics statistics() {
            return core.view().statistics(core.players().count());
        }

        @Override
        public InstanceView create(String group) {
            var spec = groups().stream().filter(g -> g.name().equals(group)).findFirst().orElseThrow(() -> AetherException.notFound("Group", group));
            return core.view().view(core.instances().create(spec.kind(), new CreateInstanceRequest(group, null, 1, true)).getFirst());
        }

        private Instance find(String idOrName) {
            return core.instanceRepository().find(idOrName).orElseThrow(() -> AetherException.notFound("Instance", idOrName));
        }

        @Override
        public void start(String instance) {
            core.instances().start(find(instance));
        }

        @Override
        public void stop(String instance) {
            core.instances().stop(find(instance), false);
        }

        @Override
        public void restart(String instance) {
            core.instances().restart(find(instance));
        }

        @Override
        public void command(String instance, String line) {
            core.instances().command(find(instance), line).join();
        }
    }
}
