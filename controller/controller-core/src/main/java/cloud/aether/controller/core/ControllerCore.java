package cloud.aether.controller.core;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Threads;
import cloud.aether.controller.database.AccountRepository;
import cloud.aether.controller.database.AlertRepository;
import cloud.aether.controller.database.AuditRepository;
import cloud.aether.controller.database.BackupRepository;
import cloud.aether.controller.database.Database;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.MetricsRepository;
import cloud.aether.controller.database.ModuleRepository;
import cloud.aether.controller.database.PlayerRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.controller.database.SettingsRepository;
import cloud.aether.controller.database.TemplateRepository;
import cloud.aether.controller.security.AccountService;
import cloud.aether.controller.security.SecurityConfig;

import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.function.ToDoubleBiFunction;

/** Assembles the controller's services. The composition is explicit so that it is the same in tests and in production. */
public final class ControllerCore implements AutoCloseable {
    /**
     * @param advertisedAddress host:port under which nodes reach the controller
     * @param dataDirectory     holds template archives
     */
    public record Options(CoreConfig cluster, SecurityConfig security, SecretBox secrets, String tlsFingerprint, String advertisedAddress,
                          Path dataDirectory) {
    }

    private final ExecutorService workers = Threads.virtual("aether-worker");
    private final EventBus events;
    private final ClusterState state;
    private final RootRepository rootRepository;
    private final InstanceRepository instanceRepository;
    private final AuditRepository audit;
    private final ModuleRepository modules;
    private final AccountService accounts;
    private final Settings settings;
    private final ClusterView view;
    private final InstanceService instances;
    private final TemplateService templates;
    private final RootService roots;
    private final GroupService groups;
    private final ProxyDirectory proxies;
    private final PlayerService players;
    private final ConsoleHub consoles;
    private final RolloutService rollouts;
    private final MonitoringService monitoring;
    private final BackupService backups;
    private final Diagnostics diagnostics;
    private final CloudApi api;
    private final NodeEvents nodeEvents;
    private final ControlPlane controlPlane;
    private final Reconciler reconciler;
    private final BackendDirectory backends;
    private final NodeGateway gateway;
    private final List<ToDoubleBiFunction<GroupSpec, Root>> scorers = new CopyOnWriteArrayList<>();

    public ControllerCore(Database database, NodeGateway gateway, Options options, Clock clock) {
        this.gateway = gateway;
        events = new EventBus(clock);
        state = new ClusterState(options.cluster(), clock);
        rootRepository = new RootRepository(database);
        instanceRepository = new InstanceRepository(database);
        audit = new AuditRepository(database);
        modules = new ModuleRepository(database);
        var groupRepository = new GroupRepository(database);
        var templateRepository = new TemplateRepository(database);
        var playerRepository = new PlayerRepository(database);
        accounts = new AccountService(new AccountRepository(database), options.security(), clock);
        settings = new Settings(new SettingsRepository(database), options.secrets(), events);
        view = new ClusterView(rootRepository, instanceRepository, state);
        instances = new InstanceService(instanceRepository, groupRepository, view, state, gateway, events, clock);
        templates = new TemplateService(templateRepository, groupRepository, events, options.dataDirectory().resolve("templates"));
        roots = new RootService(rootRepository, instanceRepository, view, state, instances, gateway, events, options.cluster(), clock,
            options.tlsFingerprint(), options.advertisedAddress());
        groups = new GroupService(groupRepository, instanceRepository, templateRepository, instances, events);
        proxies = new ProxyDirectory(groups, instanceRepository, rootRepository, state);
        players = new PlayerService(playerRepository, instanceRepository, instances, events, clock);
        consoles = new ConsoleHub(instances);
        rollouts = new RolloutService(templates, groupRepository, instanceRepository, instances, workers, options.cluster(), clock);
        monitoring = new MonitoringService(new MetricsRepository(database), new AlertRepository(database), instanceRepository, view, state, players,
            events, options.cluster(), clock);
        backups = new BackupService(new BackupRepository(database), instanceRepository, groupRepository, rootRepository, instances, monitoring, gateway,
            events, workers, clock, ZoneId.systemDefault());
        diagnostics = new Diagnostics(database, groupRepository, instanceRepository, templates, view, state, settings);
        reconciler = new Reconciler(instanceRepository, groupRepository, instances, view, state, new Scheduler(scorers), templates, settings, gateway,
            workers, options.cluster(), clock);
        backends = new BackendDirectory(instanceRepository, groupRepository, rootRepository, state, gateway);
        api = new CloudApi(this, groupRepository);
        nodeEvents = new NodeEvents(rootRepository, instanceRepository, state, view, instances, players, templates, backends, consoles, settings,
            gateway, events, backups, api);
        controlPlane = new ControlPlane(state, rootRepository, instances, reconciler, new ScalingEngine(groupRepository, instanceRepository, state, clock),
            backends, players, monitoring, backups, accounts, audit, playerRepository, options.cluster(), workers);
    }

    /** Which proxies should get new connections. */
    public ProxyDirectory proxies() {
        return proxies;
    }

    public EventBus events() {
        return events;
    }

    public ClusterState state() {
        return state;
    }

    public RootRepository rootRepository() {
        return rootRepository;
    }

    public InstanceRepository instanceRepository() {
        return instanceRepository;
    }

    public AuditRepository audit() {
        return audit;
    }

    public ModuleRepository modules() {
        return modules;
    }

    public AccountService accounts() {
        return accounts;
    }

    public Settings settings() {
        return settings;
    }

    public ClusterView view() {
        return view;
    }

    public InstanceService instances() {
        return instances;
    }

    public TemplateService templates() {
        return templates;
    }

    public RootService roots() {
        return roots;
    }

    public GroupService groups() {
        return groups;
    }

    public PlayerService players() {
        return players;
    }

    public ConsoleHub consoles() {
        return consoles;
    }

    public RolloutService rollouts() {
        return rollouts;
    }

    public MonitoringService monitoring() {
        return monitoring;
    }

    public BackupService backups() {
        return backups;
    }

    public Diagnostics diagnostics() {
        return diagnostics;
    }

    /** What plugins and modules can do with players, servers and groups. */
    public CloudApi api() {
        return api;
    }

    public NodeEvents nodeEvents() {
        return nodeEvents;
    }

    public ControlPlane controlPlane() {
        return controlPlane;
    }

    public NodeGateway nodes() {
        return gateway;
    }

    /** Additional placement preferences; modules add to this list. Higher results are preferred. */
    public List<ToDoubleBiFunction<GroupSpec, Root>> schedulerScorers() {
        return scorers;
    }

    Reconciler reconciler() {
        return reconciler;
    }

    BackendDirectory backends() {
        return backends;
    }

    ExecutorService workers() {
        return workers;
    }

    @Override
    public void close() {
        controlPlane.close();
        events.close();
        workers.shutdown();
    }
}
