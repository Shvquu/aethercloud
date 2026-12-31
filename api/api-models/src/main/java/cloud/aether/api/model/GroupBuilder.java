package cloud.aether.api.model;

import cloud.aether.common.minecraft.SoftwareType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Makes and changes definitions of groups.
 *
 * <pre>{@code
 * var bedwars = GroupBuilder.server("BedWars", "26.3").instances(2, 10).playersPerServer(16).memory(1024, 3072)
 *     .templates("Global", "BedWars").variable("mode", "solo").build();
 * }</pre>
 *
 * What is not set keeps the default, or the value of the definition the builder started with. The controller checks the values when
 * the group is saved. The settings are described in CONFIGURATION.md.
 */
public final class GroupBuilder {
    private final String name;
    private SoftwareType software;
    private String minecraftVersion;
    private Integer build;
    private String description;
    private int minServers;
    private int maxServers;
    private GroupSpec.Memory memory;
    private double cpuLimit;
    private int ramLimit;
    private int diskMb;
    private ScalingSpec scaling = ScalingSpec.defaults();
    private PlacementSpec placement = PlacementSpec.anywhere();
    private RecoverySpec recovery = RecoverySpec.defaults();
    private RoutingSpec routing = RoutingSpec.defaults();
    private List<String> templates = List.of();
    private Boolean autoStart;
    private boolean persistent;
    private boolean maintenance;
    private int priority;
    private GroupSpec.Ports ports;
    private List<String> jvmArgs = List.of();
    private final Map<String, String> properties = new LinkedHashMap<>();
    private final Map<String, String> variables = new LinkedHashMap<>();
    private Integer startupTimeoutSeconds;
    private Integer stopTimeoutSeconds;
    private BackupSpec backup = BackupSpec.defaults();
    private Boolean kickAtMaintenance;
    private final Map<String, String> messages = new LinkedHashMap<>();
    private ProxySpec proxy;
    private List<String> pluginPermissions;

    private GroupBuilder(String name, SoftwareType software, String minecraftVersion) {
        this.name = name;
        this.software = software;
        this.minecraftVersion = minecraftVersion;
    }

    GroupBuilder(GroupSpec spec) {
        this(spec.name(), spec.type(), spec.minecraftVersion());
        build = spec.build();
        description = spec.description();
        minServers = spec.minServers();
        maxServers = spec.maxServers();
        memory = spec.memory();
        cpuLimit = spec.resources().cpuLimit();
        ramLimit = spec.resources().ramLimit();
        diskMb = spec.resources().diskMb();
        scaling = spec.scaling();
        placement = spec.placement();
        recovery = spec.recovery();
        routing = spec.routing();
        templates = spec.templates();
        autoStart = spec.autoStart();
        persistent = spec.persistent();
        maintenance = spec.maintenance();
        priority = spec.priority();
        ports = spec.ports();
        jvmArgs = spec.jvmArgs();
        properties.putAll(spec.properties());
        variables.putAll(spec.variables());
        startupTimeoutSeconds = spec.startupTimeoutSeconds();
        stopTimeoutSeconds = spec.stopTimeoutSeconds();
        backup = spec.backup();
        kickAtMaintenance = spec.kickAtMaintenance();
        messages.putAll(spec.messages());
        proxy = spec.proxy();
        pluginPermissions = spec.pluginPermissions();
    }

    /** A new group of Paper servers. */
    public static GroupBuilder server(String name, String minecraftVersion) {
        return new GroupBuilder(name, SoftwareType.PAPER, minecraftVersion);
    }

    /** A new group of Velocity proxies with the newest version. */
    public static GroupBuilder proxy(String name) {
        return new GroupBuilder(name, SoftwareType.VELOCITY, null);
    }

    public GroupSpec build() {
        return new GroupSpec(name, software, minecraftVersion, build, description, minServers, maxServers, memory,
            new GroupSpec.Resources(cpuLimit, ramLimit, diskMb), scaling, placement, recovery, routing, templates, autoStart, persistent, maintenance, priority,
            ports, jvmArgs, properties, variables, startupTimeoutSeconds, stopTimeoutSeconds, backup, kickAtMaintenance, messages, proxy,
            pluginPermissions);
    }

    public String name() {
        return name;
    }

    // ---- software and size ---------------------------------------------------------------------------------------

    public GroupBuilder software(SoftwareType value) {
        software = value;
        return this;
    }

    /** Release for servers, such as {@code 26.3}. For proxies the version of Velocity, or {@code latest}. */
    public GroupBuilder minecraftVersion(String value) {
        minecraftVersion = value;
        return this;
    }

    /** Pinned build of the software; null for the newest stable one. */
    public GroupBuilder build(Integer value) {
        build = value;
        return this;
    }

    public GroupBuilder description(String value) {
        description = value;
        return this;
    }

    /**
     * @param min instances that always run
     * @param max most instances the group may have
     */
    public GroupBuilder instances(int min, int max) {
        minServers = min;
        maxServers = max;
        return this;
    }

    /** Heap in MiB. The memory that is reserved on the root is calculated from it, unless {@link #ramLimit} is called afterwards. */
    public GroupBuilder memory(int min, int max) {
        memory = new GroupSpec.Memory(min, max);
        ramLimit = 0;
        return this;
    }

    /** MiB that are reserved on the root; 0 calculates it from the heap. */
    public GroupBuilder ramLimit(int value) {
        ramLimit = value;
        return this;
    }

    /** Cores that Java may use. */
    public GroupBuilder cpuLimit(double value) {
        cpuLimit = value;
        return this;
    }

    /** MiB of disk that are reserved on the root. */
    public GroupBuilder diskMb(int value) {
        diskMb = value;
        return this;
    }

    // ---- scaling -------------------------------------------------------------------------------------------------

    public GroupBuilder scaling(ScalingSpec value) {
        scaling = value;
        return this;
    }

    /** Player slots of one instance. */
    public GroupBuilder playersPerServer(int value) {
        scaling = new ScalingSpec(scaling.enabled(), scaling.minPlayers(), value, scaling.scaleUpThreshold(), scaling.scaleDownThreshold(), scaling.cpuThreshold(),
            scaling.cooldownSeconds(), scaling.manualCount());
        return this;
    }

    /** Starts and stops instances as needed. */
    public GroupBuilder autoScaling(boolean enabled) {
        scaling = new ScalingSpec(enabled, scaling.minPlayers(), scaling.maxPlayers(), scaling.scaleUpThreshold(), scaling.scaleDownThreshold(),
            scaling.cpuThreshold(), scaling.cooldownSeconds(), scaling.manualCount());
        return this;
    }

    /**
     * Starts and stops instances as needed.
     *
     * @param up   percent of the player slots in use at which an instance is added
     * @param down percent below which an empty instance is removed
     */
    public GroupBuilder autoScaling(int up, int down) {
        scaling = new ScalingSpec(true, scaling.minPlayers(), scaling.maxPlayers(), up, down, scaling.cpuThreshold(), scaling.cooldownSeconds(), scaling.manualCount());
        return this;
    }

    /** Exactly so many instances; null returns to automatic scaling. */
    public GroupBuilder fixedCount(Integer value) {
        scaling = scaling.withManualCount(value);
        return this;
    }

    // ---- players -------------------------------------------------------------------------------------------------

    public GroupBuilder routing(RoutingSpec value) {
        routing = value;
        return this;
    }

    /** How a server of the group is chosen for a player, such as {@link RoutingSpec#LOWEST_PLAYERS}. */
    public GroupBuilder routingStrategy(String value) {
        routing = new RoutingSpec(value, routing.initial(), routing.priority(), routing.fallbackGroups());
        return this;
    }

    /** Whether joining players come here, and which group they try first: the one with the highest priority. */
    public GroupBuilder initial(boolean value, int priority) {
        routing = new RoutingSpec(routing.strategy(), value, priority, routing.fallbackGroups());
        return this;
    }

    /** Where players go when their server stops, in this order. */
    public GroupBuilder fallbackGroups(String... groups) {
        routing = new RoutingSpec(routing.strategy(), routing.initial(), routing.priority(), Arrays.asList(groups));
        return this;
    }

    /** Only players with permission can join. */
    public GroupBuilder maintenance(boolean value) {
        maintenance = value;
        return this;
    }

    /** Whether players without permission have to leave when maintenance begins, and are not only kept out. */
    public GroupBuilder kickAtMaintenance(boolean value) {
        kickAtMaintenance = value;
        return this;
    }

    /** A text for players, see {@link GroupSpec#PROXY_MESSAGES} and {@link GroupSpec#SERVER_MESSAGES}; null returns to the default. */
    public GroupBuilder message(String key, String miniMessage) {
        put(messages, key, miniMessage);
        return this;
    }

    /** What players see of the proxies of a proxy group. */
    public GroupBuilder proxy(ProxySpec value) {
        proxy = value;
        return this;
    }

    /** Texts above and below the list of players, which take turns; for proxy groups. */
    public GroupBuilder tablist(int intervalSeconds, ProxySpec.Page... pages) {
        var look = look();
        return proxy(new ProxySpec(new ProxySpec.Tablist(intervalSeconds, List.of(pages)), look.motd(), look.maintenanceMotd()));
    }

    /** Texts for the server list, one of which is chosen each time; for proxy groups. */
    public GroupBuilder motd(ProxySpec.Motd... entries) {
        var look = look();
        return proxy(new ProxySpec(look.tablist(), List.of(entries), look.maintenanceMotd()));
    }

    /** Texts for the server list during maintenance; for proxy groups. */
    public GroupBuilder maintenanceMotd(ProxySpec.Motd... entries) {
        var look = look();
        return proxy(new ProxySpec(look.tablist(), look.motd(), List.of(entries)));
    }

    private ProxySpec look() {
        return proxy == null ? ProxySpec.defaults() : proxy;
    }

    // ---- content -------------------------------------------------------------------------------------------------

    /** Templates in the order they are copied; files of later ones win. */
    public GroupBuilder templates(String... names) {
        return templates(Arrays.asList(names));
    }

    public GroupBuilder templates(List<String> names) {
        templates = List.copyOf(names);
        return this;
    }

    public GroupBuilder addTemplate(String value) {
        var all = new ArrayList<>(templates);
        if (!all.contains(value)) {
            all.add(value);
        }
        return templates(all);
    }

    public GroupBuilder removeTemplate(String value) {
        return templates(templates.stream().filter(t -> !t.equals(value)).toList());
    }

    /** A variable for template files, which plugins on the servers read as metadata; null removes it. */
    public GroupBuilder variable(String key, String value) {
        put(variables, key, value);
        return this;
    }

    /** Replaces all variables. */
    public GroupBuilder variables(Map<String, String> values) {
        variables.clear();
        variables.putAll(values);
        return this;
    }

    /** An entry of {@code server.properties}, or of {@code velocity.toml} for proxies; null removes it. */
    public GroupBuilder property(String key, String value) {
        put(properties, key, value);
        return this;
    }

    /** Replaces all properties. */
    public GroupBuilder properties(Map<String, String> values) {
        properties.clear();
        properties.putAll(values);
        return this;
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (value == null) {
            map.remove(key);
        } else {
            map.put(key, value);
        }
    }

    /** More options for Java, beginning with {@code -X} or {@code -D}. */
    public GroupBuilder jvmArgs(String... values) {
        jvmArgs = List.of(values);
        return this;
    }

    /** Instances keep their files and stay on their root. */
    public GroupBuilder persistent(boolean value) {
        persistent = value;
        return this;
    }

    /** Backups of persistent instances. */
    public GroupBuilder backup(BackupSpec value) {
        backup = value;
        return this;
    }

    // ---- operation -----------------------------------------------------------------------------------------------

    public GroupBuilder placement(PlacementSpec value) {
        placement = value;
        return this;
    }

    /** Runs instances only on these roots; none allows all of them. */
    public GroupBuilder roots(String... names) {
        placement = new PlacementSpec(Arrays.asList(names), placement.excludeRoots(), placement.rootGroups(), placement.regions(), placement.tags(), placement.spread());
        return this;
    }

    public GroupBuilder recovery(RecoverySpec value) {
        recovery = value;
        return this;
    }

    /** Whether instances start right after they are created. */
    public GroupBuilder autoStart(boolean value) {
        autoStart = value;
        return this;
    }

    /** When there is not enough room on the roots, groups with higher values come first. */
    public GroupBuilder priority(int value) {
        priority = value;
        return this;
    }

    /** Port range on the root; 0 and 0 use the range of the root. */
    public GroupBuilder ports(int start, int end) {
        ports = new GroupSpec.Ports(start, end);
        return this;
    }

    /** Time after which an instance that is not ready counts as crashed. */
    public GroupBuilder startupTimeoutSeconds(int value) {
        startupTimeoutSeconds = value;
        return this;
    }

    /** Time after which the process of a stopping instance is ended. */
    public GroupBuilder stopTimeoutSeconds(int value) {
        stopTimeoutSeconds = value;
        return this;
    }

    /** What plugins on the instances of the group may do, see {@link Permissions#PLUGIN}. */
    public GroupBuilder pluginPermissions(String... values) {
        pluginPermissions = List.of(values);
        return this;
    }
}
