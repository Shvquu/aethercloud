package cloud.aether.bridge.paper;

import cloud.aether.api.GroupAPI;
import cloud.aether.api.PlayerAPI;
import cloud.aether.api.ServerAPI;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.bridge.api.AetherAPI;
import cloud.aether.bridge.api.AetherProvider;
import cloud.aether.bridge.api.CloudManager;
import cloud.aether.bridge.api.EventManager;
import cloud.aether.bridge.api.PlayerManager;
import cloud.aether.bridge.api.ServerManager;
import cloud.aether.bridge.api.ServiceManager;
import cloud.aether.bridge.api.event.ConnectionChangedEvent;
import cloud.aether.bridge.api.event.MetadataChangedEvent;
import cloud.aether.bridge.api.event.ServerStoppingEvent;
import cloud.aether.link.LinkClient;
import cloud.aether.link.PlayerChannel;
import cloud.aether.protocol.CloudCalls;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.protocol.message.NodeMessages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Connects a Paper server to its AETHER node and offers {@link AetherAPI} to other plugins. */
public final class AetherBridgePlugin extends JavaPlugin implements Listener, LinkClient.Handler, AetherAPI {
    /** Set by the node for groups that players join directly. Elsewhere the proxies enforce maintenance. */
    private static final String STANDALONE = "aether.standalone";
    private static final long STALLED = Duration.ofSeconds(10).toNanos();

    private record Tick(Double tps, Double mspt, int maxPlayers, long at) {
    }

    private final Executor mainThread = task -> {
        if (isEnabled()) {
            Bukkit.getGlobalRegionScheduler().execute(this, task);
        }
    };
    private final Subscriptions subscriptions = new Subscriptions();
    private LinkClient link;
    private BridgeEvents events;
    private BridgeServers servers;
    private BridgePlayers players;
    private BridgeCloud cloud;
    private BridgeServices services;
    private CloudCalls calls;
    private volatile Tick tick;
    /** Players that may join during maintenance; collected on the main thread because logins are checked on others. */
    private volatile Set<UUID> privileged = Set.of();
    private boolean connected;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        link = LinkClient.fromEnvironment(System.getenv(), Bukkit.getName() + " " + Bukkit.getVersion(), this).orElse(null);
        if (link == null) {
            getSLF4JLogger().warn("This server was not started by an AETHER node; AETHER-Bridge has nothing to do");
            return;
        }
        var log = getSLF4JLogger();
        events = new BridgeEvents(log, subscriptions, mainThread);
        servers = new BridgeServers(link::instance, this::status, Bukkit.getMinecraftVersion(), events::fire);
        players = new BridgePlayers(this, link, servers);
        cloud = new BridgeCloud(log, subscriptions, link);
        services = new BridgeServices(subscriptions);
        calls = new CloudCalls(link::call);
        observe();
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, PlayerChannel.ID);
        Bukkit.getPluginManager().registerEvents(players, this);
        Bukkit.getPluginManager().registerEvents(this, this);
        // After a reload there are players already.
        Bukkit.getOnlinePlayers().forEach(p -> players.onJoin(new org.bukkit.event.player.PlayerJoinEvent(p, (Component) null)));
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> observe(), 20, 20);
        AetherProvider.set(this);
        link.start();
    }

    @Override
    public void onDisable() {
        if (link == null) {
            return;
        }
        AetherProvider.remove(this);
        // The last players have just left; tell the node before the process ends.
        link.close(Bukkit.isStopping() ? Duration.ofSeconds(2) : Duration.ZERO);
        subscriptions.closeAll();
    }

    /** Reads on the main thread what the link reports from its own. */
    private void observe() {
        var tps = Bukkit.getTPS();
        tick = new Tick(Math.min(20.0, tps[0]), Bukkit.getAverageTickTime(), Bukkit.getMaxPlayers(), System.nanoTime());
        if (link.instance().maintenance() && isStandalone()) {
            var allowed = new HashSet<UUID>();
            Bukkit.getOperators().forEach(p -> allowed.add(p.getUniqueId()));
            Bukkit.getWhitelistedPlayers().forEach(p -> allowed.add(p.getUniqueId()));
            privileged = allowed;
        }
        if (link.isConnected() != connected) {
            connected = !connected;
            events.fire(new ConnectionChangedEvent(connected));
        }
    }

    private boolean isStandalone() {
        return "true".equals(link.instance().attributes().get(STANDALONE));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLoad(ServerLoadEvent event) {
        link.ready();
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin() != this) {
            subscriptions.closeOwnedBy(event.getPlugin().getClass().getClassLoader());
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (link.instance().maintenance() && isStandalone() && !privileged.contains(event.getUniqueId())) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, message("messages.maintenance", ""));
        }
    }

    private Component message(String key, String reason) {
        return MiniMessage.miniMessage().deserialize(getConfig().getString(key, ""), Placeholder.unparsed("reason", reason),
            Placeholder.unparsed("server", link.instance().name()));
    }

    // ---- LinkClient.Handler, never on the main thread ------------------------------------------------------------

    @Override
    public LinkMessages.Status status() {
        var last = tick;
        var runtime = Runtime.getRuntime();
        // While the main thread hangs nobody updates the numbers, and the old ones would hide the problem.
        boolean stalled = System.nanoTime() - last.at > STALLED;
        return new LinkMessages.Status(players.count(), last.maxPlayers, stalled ? Double.valueOf(0) : last.tps, last.mspt,
            (runtime.totalMemory() - runtime.freeMemory()) >> 20, runtime.maxMemory() >> 20);
    }

    @Override
    public List<NodeMessages.PlayerSnapshot.Player> players() {
        return players.snapshot();
    }

    @Override
    public void connected(LinkMessages.InstanceInfo instance) {
        instanceChanged(instance);
    }

    @Override
    public void instanceChanged(LinkMessages.InstanceInfo instance) {
        events.fire(new MetadataChangedEvent(instance.maintenance(), java.util.Map.copyOf(instance.attributes())));
    }

    @Override
    public void backendsChanged(Backends.Snapshot backends) {
        servers.apply(backends);
    }

    @Override
    public CompletableFuture<Void> stopping(String reason, int seconds) {
        events.fire(new ServerStoppingEvent(reason));
        if (players.count() == 0) {
            return CompletableFuture.completedFuture(null);
        }
        var notice = message("messages.stopping", reason);
        for (var player : players.online()) {
            player.sendMessage(notice);
        }
        var done = new CompletableFuture<Void>();
        long delay = Math.clamp(getConfig().getLong("stop-delay-seconds", 3), 0, 8);
        CompletableFuture.delayedExecutor(delay, TimeUnit.SECONDS).execute(() -> {
            // Proxies move the players to another server, which looks better than being kicked and caught.
            boolean asked = false;
            for (var player : players.online()) {
                asked |= players.request(player.getUniqueId(), new PlayerChannel(PlayerChannel.Action.LEAVE, ""));
            }
            awaitEmpty(done, asked ? 15 : 0);
        });
        return done;
    }

    private void awaitEmpty(CompletableFuture<Void> done, int rounds) {
        if (rounds == 0 || players.count() == 0) {
            done.complete(null);
        } else {
            CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS).execute(() -> awaitEmpty(done, rounds - 1));
        }
    }

    @Override
    public void message(NodeMessages.CloudMessage message) {
        cloud.deliver(message);
    }

    @Override
    public void command(String line) {
        mainThread.execute(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line));
    }

    @Override
    public CompletableFuture<Void> kick(UUID uuid, String reason) {
        var player = players.get(uuid);
        var done = new CompletableFuture<Void>();
        if (player == null || !player.getScheduler().execute(this, () -> {
            player.kick(Component.text(reason));
            done.complete(null);
        }, () -> done.complete(null), 1)) {
            // Already gone, which is what was asked for.
            done.complete(null);
        }
        return done;
    }

    @Override
    public void show(List<UUID> receivers, PlayerMessage message) {
        for (var uuid : receivers) {
            var player = players.get(uuid);
            if (player != null) {
                Messages.show(player, message);
            }
        }
    }

    // ---- /aether -------------------------------------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (link == null) {
            sender.sendMessage(Component.text("This server was not started by an AETHER node.", NamedTextColor.RED));
            return true;
        }
        var me = servers.getCurrentServer();
        sender.sendMessage(Component.text("AETHER " + cloud.getVersion(), NamedTextColor.LIGHT_PURPLE)
            .append(Component.text(" " + me.name() + " (group " + me.group() + ") on " + servers.getNodeName(), NamedTextColor.WHITE)));
        sender.sendMessage(Component.text(link.isConnected() ? "Connected; the network has " + servers.getServers().size() + " servers with "
            + players.getNetworkPlayerCount() + " players" : "Not connected to the node agent; trying again", NamedTextColor.GRAY));
        return true;
    }

    // ---- AetherAPI -----------------------------------------------------------------------------------------------

    @Override
    public ServerManager getServerManager() {
        return servers;
    }

    @Override
    public PlayerManager getPlayerManager() {
        return players;
    }

    @Override
    public CloudManager getCloudManager() {
        return cloud;
    }

    @Override
    public EventManager getEventManager() {
        return events;
    }

    @Override
    public ServiceManager getServiceManager() {
        return services;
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
