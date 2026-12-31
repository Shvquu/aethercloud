package cloud.aether.api.model;

import cloud.aether.common.config.Validatable;
import cloud.aether.common.minecraft.Compatibility;
import cloud.aether.common.minecraft.MinecraftVersion;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.Ids;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Definition of a server group or proxy group.
 *
 * @param minecraftVersion release for servers, Velocity version for proxies ({@code latest} is allowed for proxies)
 * @param build      pinned software build, or null for the newest stable one
 * @param persistent instances keep their directory and stay on their root
 * @param properties additional {@code server.properties} entries
 * @param variables  template variables, available to files as {@code ${name}}
 * @param backup     backups of persistent instances
 * @param kickAtMaintenance players without the permission to stay have to leave when maintenance begins: those on a server group are moved to its
 *                          fallback groups, those on a proxy group are disconnected
 * @param messages   texts for players in place of those in {@code aether-proxy.properties}, see {@link #PROXY_MESSAGES} and {@link #SERVER_MESSAGES}
 * @param proxy      what players see of the proxies; null for server groups
 * @param pluginPermissions what plugins on the instances of the group may do with the network through {@code PlayerAPI}, {@code ServerAPI} and
 *                   {@code GroupAPI}: names from {@link Permissions#PLUGIN}, or wildcards for them
 */
public record GroupSpec(String name, SoftwareType type, String minecraftVersion, Integer build, String description,
                        int minServers, int maxServers, Memory memory, Resources resources, ScalingSpec scaling,
                        PlacementSpec placement, RecoverySpec recovery, RoutingSpec routing, List<String> templates,
                        Boolean autoStart, boolean persistent, boolean maintenance, int priority, Ports ports,
                        List<String> jvmArgs, Map<String, String> properties, Map<String, String> variables,
                        Integer startupTimeoutSeconds, Integer stopTimeoutSeconds, BackupSpec backup,
                        Boolean kickAtMaintenance, Map<String, String> messages, ProxySpec proxy,
                        List<String> pluginPermissions) implements Validatable {
    /** Names of the messages that a proxy group can set. */
    public static final Set<String> PROXY_MESSAGES = Set.of("maintenance", "server-maintenance", "no-server", "moved", "kicked", "already-there",
        "unavailable", "restart", "server-started", "server-stopped");
    /** Names of the messages that a server group can set. They come before those of the proxy group. */
    public static final Set<String> SERVER_MESSAGES = Set.of("maintenance", "moved", "kicked");

    /** Heap size in MiB. */
    public record Memory(int min, int max) {
    }

    /**
     * @param cpuLimit CPU cores available to the JVM
     * @param ramLimit MiB reserved on the root, including JVM overhead beyond the heap
     * @param diskMb   MiB of disk reserved on the root
     */
    public record Resources(double cpuLimit, int ramLimit, int diskMb) {
    }

    /** Port range used on the root; 0 uses the range configured for the root. */
    public record Ports(int start, int end) {
    }

    public GroupSpec {
        type = type == null ? SoftwareType.PAPER : type;
        minecraftVersion = minecraftVersion == null && type.isProxy() ? "latest" : minecraftVersion;
        memory = memory == null ? (type.isProxy() ? new Memory(512, 512) : new Memory(1024, 2048)) : memory;
        memory = memory.min() == 0 ? new Memory(Math.min(memory.max(), 512), memory.max()) : memory;
        resources = resources == null ? new Resources(0, 0, 0) : resources;
        resources = new Resources(
            resources.cpuLimit() == 0 ? (type.isProxy() ? 1 : 2) : resources.cpuLimit(),
            resources.ramLimit() == 0 ? overheadFor(memory.max()) : resources.ramLimit(),
            resources.diskMb() == 0 ? 1024 : resources.diskMb());
        maxServers = maxServers == 0 ? Math.max(minServers, 1) : maxServers;
        scaling = scaling == null ? ScalingSpec.defaults() : scaling;
        placement = placement == null ? PlacementSpec.anywhere() : placement;
        recovery = recovery == null ? RecoverySpec.defaults() : recovery;
        routing = routing == null ? RoutingSpec.defaults() : routing;
        templates = templates == null ? List.of() : List.copyOf(templates);
        autoStart = autoStart == null || autoStart;
        ports = ports == null ? new Ports(0, 0) : ports;
        jvmArgs = jvmArgs == null ? List.of() : List.copyOf(jvmArgs);
        properties = properties == null ? Map.of() : Map.copyOf(properties);
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        startupTimeoutSeconds = startupTimeoutSeconds == null ? 180 : startupTimeoutSeconds;
        stopTimeoutSeconds = stopTimeoutSeconds == null ? 45 : stopTimeoutSeconds;
        backup = backup == null ? BackupSpec.defaults() : backup;
        kickAtMaintenance = kickAtMaintenance == null || kickAtMaintenance;
        messages = messages == null ? Map.of() : Map.copyOf(messages);
        proxy = proxy == null && type.isProxy() ? ProxySpec.defaults() : proxy;
        pluginPermissions = pluginPermissions == null ? Permissions.PLUGIN_DEFAULT : List.copyOf(pluginPermissions);
    }

    /** The definition as of version 1.0. {@link GroupBuilder} makes one without a list of 24 values. */
    public GroupSpec(String name, SoftwareType type, String minecraftVersion, Integer build, String description, int minServers, int maxServers, Memory memory,
                     Resources resources, ScalingSpec scaling, PlacementSpec placement, RecoverySpec recovery, RoutingSpec routing, List<String> templates,
                     Boolean autoStart, boolean persistent, boolean maintenance, int priority, Ports ports, List<String> jvmArgs, Map<String, String> properties,
                     Map<String, String> variables, Integer startupTimeoutSeconds, Integer stopTimeoutSeconds) {
        this(name, type, minecraftVersion, build, description, minServers, maxServers, memory, resources, scaling, placement, recovery, routing, templates,
            autoStart, persistent, maintenance, priority, ports, jvmArgs, properties, variables, startupTimeoutSeconds, stopTimeoutSeconds, null, null, null, null,
            null);
    }

    /** Heap plus room for metaspace, thread stacks and direct buffers. */
    private static int overheadFor(int heap) {
        return heap + Math.max(256, heap / 8);
    }

    @JsonIgnore
    public InstanceKind kind() {
        return type.isProxy() ? InstanceKind.PROXY : InstanceKind.SERVER;
    }

    @JsonIgnore
    public RecoverySpec.RootFailurePolicy rootFailurePolicy() {
        if (recovery.onRootFailure() != null) {
            return recovery.onRootFailure();
        }
        return persistent ? RecoverySpec.RootFailurePolicy.WAIT : RecoverySpec.RootFailurePolicy.REPROVISION;
    }

    /** A builder that starts with this definition. */
    public GroupBuilder edit() {
        return new GroupBuilder(this);
    }

    public GroupSpec withMaintenance(boolean value) {
        return edit().maintenance(value).build();
    }

    public GroupSpec withScaling(ScalingSpec value) {
        return edit().scaling(value).build();
    }

    @Override
    public void validate(Consumer<String> problems) {
        if (!Ids.isValidName(name) || name.length() > 32) {
            problems.accept("name must be 1-32 characters of letters, digits, '-' or '_'");
        }
        validateVersion(problems);
        if (minServers < 0 || maxServers < 1 || maxServers > 1000 || minServers > maxServers) {
            problems.accept("min-servers and max-servers must satisfy 0 <= min <= max <= 1000 with max >= 1");
        }
        if (memory.min() < 128 || memory.max() < memory.min()) {
            problems.accept("memory must satisfy 128 <= min <= max (MiB)");
        }
        if (resources.ramLimit() < memory.max()) {
            problems.accept("resources.ram-limit must be at least memory.max");
        }
        if (resources.cpuLimit() < 0.1 || resources.cpuLimit() > 512) {
            problems.accept("resources.cpu-limit must be between 0.1 and 512");
        }
        if (ports.start() != 0 && (ports.start() < 1024 || ports.end() > 65535 || ports.end() < ports.start())) {
            problems.accept("ports must be a range within 1024-65535");
        }
        for (var template : templates) {
            if (!Ids.isValidName(template)) {
                problems.accept("templates contains an invalid name: " + template);
            }
        }
        for (var argument : jvmArgs) {
            // Agents and external argument files would run code that no template review has seen.
            if (!argument.matches("-(X|D)[^\\r\\n\\u0000]+") || argument.startsWith("-XX:OnError") || argument.startsWith("-XX:OnOutOfMemoryError")
                || argument.startsWith("-XX:Flags") || argument.startsWith("-XX:VMOptionsFile") || argument.startsWith("-Xbootclasspath") || argument.startsWith("-Xrun")) {
                problems.accept("jvm-args entry is not allowed: " + argument);
            }
        }
        properties.forEach((key, value) -> {
            if (!key.matches("[A-Za-z0-9._-]+") || value.contains("\n") || value.contains("\r")) {
                problems.accept("properties contains an invalid entry: " + key);
            }
        });
        variables.keySet().stream().filter(key -> !key.matches("[A-Za-z0-9._-]+"))
            .forEach(key -> problems.accept("variables contains an invalid name: " + key));
        if (startupTimeoutSeconds < 5 || stopTimeoutSeconds < 1) {
            problems.accept("startup-timeout-seconds must be >= 5 and stop-timeout-seconds >= 1");
        }
        if (recovery.maxCrashes() < 1 || recovery.crashWindowSeconds() < 1 || recovery.rootFailureDelaySeconds() < 0) {
            problems.accept("recovery values must be positive");
        }
        if (persistent && (scaling.enabled() || scaling.manualCount() != null)) {
            problems.accept("persistent groups cannot be scaled automatically because that would create and delete data");
        }
        if (!persistent && backup.intervalHours() > 0) {
            problems.accept("only persistent groups can have automatic backups, because the files of other servers are reset at each start");
        }
        for (var permission : pluginPermissions) {
            if (!Permissions.isForPlugins(permission)) {
                problems.accept("plugin-permissions contains '" + permission + "'; possible are " + String.join(", ", Permissions.PLUGIN) + ", and wildcards such as players.*");
            }
        }
        scaling.validate(problems);
        backup.validate(problems);
        var allowed = type.isProxy() ? PROXY_MESSAGES : SERVER_MESSAGES;
        messages.forEach((key, text) -> {
            if (!allowed.contains(key)) {
                problems.accept("messages contains an unknown name: " + key + "; known are " + String.join(", ", new TreeSet<>(allowed)));
            }
            ProxySpec.checkText("messages." + key, text, problems);
        });
        if (proxy != null) {
            if (type.isProxy()) {
                proxy.validate(problems);
            } else {
                problems.accept("proxy can only be set for proxy groups");
            }
        }
    }

    private void validateVersion(Consumer<String> problems) {
        if (type.isProxy()) {
            if (!minecraftVersion.equals("latest") && !minecraftVersion.matches("[34]\\.\\d+\\.\\d+(-SNAPSHOT)?")) {
                problems.accept("minecraft-version of a proxy group must be 'latest' or a Velocity 3.x/4.x version");
            }
            return;
        }
        try {
            var version = MinecraftVersion.parse(minecraftVersion);
            if (Compatibility.familyOf(version).isEmpty()) {
                problems.accept("Minecraft " + version + " is not supported; supported are 1.21.x and 26.1 to 26.3");
            }
        } catch (IllegalArgumentException e) {
            problems.accept("minecraft-version must be a release such as 1.21.11 or 26.3");
        }
    }
}
