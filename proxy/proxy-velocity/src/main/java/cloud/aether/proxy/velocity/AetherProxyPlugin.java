package cloud.aether.proxy.velocity;

import cloud.aether.api.GroupAPI;
import cloud.aether.api.PlayerAPI;
import cloud.aether.api.ServerAPI;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.link.LinkClient;
import cloud.aether.link.PlayerChannel;
import cloud.aether.protocol.CloudCalls;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;
import cloud.aether.proxy.api.AetherProxyAPI;
import cloud.aether.proxy.api.BackendServer;
import cloud.aether.proxy.api.RoutingStrategy;
import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.proxy.ListenerBoundEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.network.ListenerType;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Makes a Velocity proxy part of an AETHER network. */
public final class AetherProxyPlugin implements LinkClient.Handler, AetherProxyAPI {
    private static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.create(PlayerChannel.NAMESPACE, PlayerChannel.NAME);

    private final ProxyServer proxy;
    private final Logger log;
    private final Path directory;
    private final Strategies strategies;
    private final Router router;
    private final Travellers travellers = new Travellers(System::nanoTime);
    private final ServerRegistry registry;
    private LinkClient link;
    private CloudCalls calls;
    private PlayerTracker tracker;
    private RoutingListener routing;
    private Maintenance maintenance;
    private Settings settings;
    private Notifications notifications;

    @Inject
    public AetherProxyPlugin(ProxyServer proxy, Logger log, @DataDirectory Path directory) {
        this.proxy = proxy;
        this.log = log;
        this.directory = directory;
        strategies = new Strategies(log);
        router = new Router(strategies, System::nanoTime);
        registry = new ServerRegistry(proxy, log);
    }

    @Subscribe(priority = 32_000)
    public void onInitialize(ProxyInitializeEvent event) throws IOException {
        link = LinkClient.fromEnvironment(System.getenv(), proxy.getVersion().getName() + " " + proxy.getVersion().getVersion(), this).orElse(null);
        if (link == null) {
            log.warn("This proxy was not started by an AETHER node; AETHER-Proxy has nothing to do");
            return;
        }
        calls = new CloudCalls(link::call);
        settings = Settings.load(directory, log);
        notifications = new Notifications(proxy, settings);
        tracker = new PlayerTracker(link, travellers);
        routing = new RoutingListener(proxy, router, travellers, settings, link::instance, log);
        proxy.getEventManager().register(this, tracker);
        maintenance = new Maintenance(proxy, router, travellers, settings, routing, this::connect);
        var tablist = new Tablist(proxy, router, settings, link::instance, () -> System.currentTimeMillis() / 1000);
        proxy.getEventManager().register(this, routing);
        proxy.getEventManager().register(this, new ServerList(proxy, router, settings, link::instance));
        proxy.getEventManager().register(this, tablist);
        proxy.getChannelRegistrar().register(CHANNEL);
        registerCommands();
        proxy.getScheduler().buildTask(this, this::probe).repeat(Duration.ofSeconds(5)).schedule();
        proxy.getScheduler().buildTask(this, () -> {
            tablist.refresh();
            maintenance.enforce();
        }).repeat(Duration.ofSeconds(1)).schedule();
        Provider.set(this);
        link.start();
    }

    private void registerCommands() {
        var commands = proxy.getCommandManager();
        var hub = settings.hubCommands();
        if (!hub.isEmpty()) {
            commands.register(commands.metaBuilder(hub.getFirst()).aliases(hub.stream().skip(1).toArray(String[]::new)).plugin(this).build(),
                (SimpleCommand) invocation -> hub(invocation.source()));
        }
        commands.register(commands.metaBuilder("cloud").plugin(this).build(), new SimpleCommand() {
            @Override
            public void execute(Invocation invocation) {
                overview(invocation.source());
            }

            @Override
            public boolean hasPermission(Invocation invocation) {
                return invocation.source().hasPermission("aether.command");
            }
        });
    }

    @Subscribe
    public void onListening(ListenerBoundEvent event) {
        if (link != null && event.getListenerType() == ListenerType.MINECRAFT) {
            link.ready();
        }
    }

    @Subscribe(priority = -32_000)
    public void onShutdown(ProxyShutdownEvent event) {
        Provider.set(null);
        if (link != null) {
            link.close(Duration.ofSeconds(2));
        }
    }

    // ---- commands ------------------------------------------------------------------------------------------------

    private void hub(CommandSource source) {
        if (!(source instanceof Player player)) {
            source.sendMessage(Component.text("Only players can use this command."));
            return;
        }
        var current = Travellers.currentServer(player);
        if (current != null && router.isInitial(current)) {
            player.sendMessage(settings.text("message.already-there"));
            return;
        }
        var target = router.initial(travellers.of(player));
        if (target.isEmpty()) {
            player.sendMessage(settings.text("message.no-server"));
        } else {
            connect(player, target.get());
        }
    }

    private void overview(CommandSource source) {
        var me = link.instance();
        source.sendMessage(Component.text("AETHER " + AetherVersion.current(), NamedTextColor.LIGHT_PURPLE)
            .append(Component.text(" " + me.name() + " (group " + me.group() + ") on " + me.node() + (link.isConnected() ? "" : ", not connected to the node agent"),
                NamedTextColor.WHITE)));
        router.servers().stream().sorted(java.util.Comparator.comparing(BackendServer::group).thenComparing(Strategies.BY_NAME)).forEach(s ->
            source.sendMessage(Component.text(" " + s.name() + "  " + s.players() + "/" + s.maxPlayers() + (s.maintenance() ? "  maintenance" : "")
                + (router.isAvailable(s.name()) ? "" : "  not reachable"), NamedTextColor.GRAY)));
    }

    // ---- moving players ------------------------------------------------------------------------------------------

    /** Connects a player and tells them when it does not work. */
    private CompletableFuture<Boolean> connect(Player player, BackendServer target) {
        var server = proxy.getServer(target.name());
        if (server.isEmpty()) {
            player.sendMessage(routing.unavailable(target.name()));
            return CompletableFuture.completedFuture(false);
        }
        return connect(player, server.get()).thenApply(ok -> {
            // Those who are kept out by maintenance have already been told.
            if (!ok && (!router.isInMaintenance(target.name()) || player.hasPermission(Travellers.BYPASS))) {
                player.sendMessage(routing.unavailable(target.name()));
            }
            return ok;
        });
    }

    private CompletableFuture<Boolean> connect(Player player, RegisteredServer server) {
        var name = Travellers.name(server);
        router.assigned(name);
        return player.createConnectionRequest(server).connect().thenApply(result -> switch (result.getStatus()) {
            case SUCCESS, ALREADY_CONNECTED -> true;
            case CONNECTION_IN_PROGRESS, CONNECTION_CANCELLED -> false;
            case SERVER_DISCONNECTED -> {
                travellers.failed(player.getUniqueId(), name);
                yield false;
            }
        }).exceptionally(e -> {
            if (router.markUnavailable(name)) {
                log.warn("Server {} runs but cannot be reached from here ({}); players are sent elsewhere until it answers", name, AetherException.describe(e));
            }
            return false;
        });
    }

    /** Requests of servers about their players. Clients can send messages with the same name; those go nowhere. */
    @Subscribe(priority = 16_000)
    public void onPluginMessage(PluginMessageEvent event) {
        if (!event.getIdentifier().equals(CHANNEL)) {
            return;
        }
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (!(event.getSource() instanceof ServerConnection connection) || link == null) {
            return;
        }
        PlayerChannel request;
        try {
            request = PlayerChannel.decode(event.getData());
        } catch (IOException e) {
            log.debug("Unreadable request of {}: {}", connection.getServerInfo().getName(), e.getMessage());
            return;
        }
        var player = connection.getPlayer();
        var from = connection.getServerInfo().getName();
        if (!from.equals(Travellers.currentServer(player))) {
            return;
        }
        switch (request.action()) {
            case SERVER -> router.server(request.target())
                .ifPresentOrElse(s -> connect(player, s), () -> player.sendMessage(routing.unavailable(request.target())));
            case GROUP -> connectToGroup(player.getUniqueId(), request.target());
            case LEAVE -> {
                router.markUnavailable(from);
                router.fallback(from, travellers.of(player)).flatMap(routing::registered).ifPresent(target -> connect(player, target).thenAccept(ok -> {
                    if (ok) {
                        player.sendMessage(routing.moved(from, Travellers.name(target)));
                    }
                }));
            }
        }
    }

    /** Asks servers that did not answer whether they do now. */
    private void probe() {
        for (var name : router.unavailable()) {
            proxy.getServer(name).ifPresent(server -> server.ping().orTimeout(4, TimeUnit.SECONDS).thenAccept(ping -> {
                router.markAvailable(name);
                log.info("Server {} answers", name);
            }).exceptionally(e -> null));
        }
    }

    // ---- LinkClient.Handler --------------------------------------------------------------------------------------

    @Override
    public LinkMessages.Status status() {
        var runtime = Runtime.getRuntime();
        return new LinkMessages.Status(tracker.count(), proxy.getConfiguration().getShowMaxPlayers(), null, null,
            (runtime.totalMemory() - runtime.freeMemory()) >> 20, runtime.maxMemory() >> 20);
    }

    @Override
    public List<NodeMessages.PlayerSnapshot.Player> players() {
        return tracker.snapshot();
    }

    @Override
    public void backendsChanged(Backends.Snapshot backends) {
        router.apply(backends);
        registry.apply(backends);
        settings.apply(backends, link.instance().group());
        maintenance.enforce();
        notifications.apply(backends);
    }

    @Override
    public void command(String line) {
        proxy.getCommandManager().executeAsync(proxy.getConsoleCommandSource(), line);
    }

    @Override
    public CompletableFuture<Void> kick(UUID uuid, String reason) {
        proxy.getPlayer(uuid).ifPresent(p -> p.disconnect(Component.text(reason)));
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> send(UUID uuid, String serverName) {
        var player = proxy.getPlayer(uuid).orElseThrow(() -> AetherException.notFound("Player", uuid.toString()));
        var server = proxy.getServer(serverName).orElseThrow(() -> AetherException.notFound("Server", serverName));
        return connect(player, server).thenAccept(ok -> {
            if (!ok) {
                throw AetherException.conflict(player.getUsername() + " could not be connected to " + serverName);
            }
        });
    }

    @Override
    public CompletableFuture<Void> sendToGroup(UUID uuid, String group, String server) {
        var player = proxy.getPlayer(uuid).orElseThrow(() -> AetherException.notFound("Player", uuid.toString()));
        return connectToGroup(uuid, group).thenAccept(ok -> {
            if (!ok) {
                throw AetherException.conflict(player.getUsername() + " could not be connected to a server of group " + group);
            }
        });
    }

    @Override
    public void show(List<UUID> players, PlayerMessage message) {
        for (var uuid : players) {
            proxy.getPlayer(uuid).ifPresent(player -> show(player, message));
        }
    }

    private void show(Player player, PlayerMessage message) {
        if (message.chat() != null) {
            player.sendMessage(settings.render(message.chat()));
        }
        if (message.actionBar() != null) {
            player.sendActionBar(settings.render(message.actionBar()));
        }
        var title = message.title();
        if (title != null) {
            player.showTitle(Title.title(title.title() == null ? Component.empty() : settings.render(title.title()),
                title.subtitle() == null ? Component.empty() : settings.render(title.subtitle()),
                Title.Times.times(Duration.ofMillis(title.fadeInMillis()), Duration.ofMillis(title.stayMillis()), Duration.ofMillis(title.fadeOutMillis()))));
        }
    }

    /** Hands the players over to other proxies, if there are any and the client is able to follow. */
    @Override
    public CompletableFuture<Void> stopping(String reason, int seconds) {
        var others = link.backends().proxies().stream().filter(p -> !p.instanceId().equals(link.instance().instanceId())).toList();
        var sameGroup = others.stream().filter(p -> p.group().equals(link.instance().group())).toList();
        var targets = sameGroup.isEmpty() ? others : sameGroup;
        var players = List.copyOf(proxy.getAllPlayers());
        int transferred = 0;
        for (var player : players) {
            if (!targets.isEmpty() && player.getProtocolVersion().noLessThan(ProtocolVersion.MINECRAFT_1_20_5)) {
                var target = targets.get(transferred++ % targets.size());
                player.transferToHost(new InetSocketAddress(target.host(), target.port()));
            } else {
                player.disconnect(settings.text("message.restart"));
            }
        }
        if (transferred > 0) {
            log.info("Handed {} players over to {}", transferred, targets.stream().map(Backends.Proxy::name).toList());
        }
        var done = new CompletableFuture<Void>();
        awaitEmpty(done, transferred == 0 ? 0 : 50);
        return done;
    }

    private void awaitEmpty(CompletableFuture<Void> done, int rounds) {
        if (rounds == 0 || proxy.getPlayerCount() == 0) {
            done.complete(null);
        } else {
            CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS).execute(() -> awaitEmpty(done, rounds - 1));
        }
    }

    // ---- AetherProxyAPI ------------------------------------------------------------------------------------------

    @Override
    public String getName() {
        return link.instance().name();
    }

    @Override
    public String getGroup() {
        return link.instance().group();
    }

    @Override
    public boolean isConnected() {
        return link.isConnected();
    }

    @Override
    public Collection<BackendServer> getServers() {
        return router.servers();
    }

    @Override
    public List<BackendServer> getServers(String group) {
        return router.servers(group);
    }

    @Override
    public Optional<BackendServer> getServer(String nameOrId) {
        return router.server(nameOrId);
    }

    @Override
    public void registerStrategy(String name, RoutingStrategy strategy) {
        strategies.register(name, strategy);
    }

    @Override
    public void unregisterStrategy(String name) {
        strategies.unregister(name);
    }

    @Override
    public Optional<BackendServer> route(UUID uuid, String group) {
        return proxy.getPlayer(uuid).flatMap(player -> router.group(group).flatMap(g -> router.toGroup(g, travellers.of(player))));
    }

    @Override
    public CompletableFuture<Boolean> connectToGroup(UUID uuid, String group) {
        var player = proxy.getPlayer(uuid);
        if (player.isEmpty()) {
            return CompletableFuture.completedFuture(false);
        }
        var target = route(uuid, group);
        if (target.isEmpty()) {
            var closed = router.group(group).filter(router::isGroupInMaintenance).filter(g -> !player.get().hasPermission(Travellers.BYPASS));
            player.get().sendMessage(closed.map(routing::groupMaintenance).orElseGet(() -> routing.unavailable(group)));
            return CompletableFuture.completedFuture(false);
        }
        return connect(player.get(), target.get());
    }

    @Override
    public PlayerAPI getPlayerAPI() {
        return calls.players();
    }

    @Override
    public ServerAPI getServerAPI() {
        return calls.servers();
    }

    @Override
    public GroupAPI getGroupAPI() {
        return calls.groups();
    }
}
