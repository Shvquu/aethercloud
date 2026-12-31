package cloud.aether.proxy.velocity;

import cloud.aether.api.model.ProxySpec;
import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.proxy.api.BackendServer;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Texts above and below the list of players. Without any in the settings, the tab list is left to the servers. */
final class Tablist {
    private final ProxyServer proxy;
    private final Router router;
    private final Settings settings;
    private final Supplier<LinkMessages.InstanceInfo> instance;
    /** Seconds since 1970, so that all proxies show the same page at the same time. */
    private final LongSupplier clock;
    private final Set<UUID> shown = ConcurrentHashMap.newKeySet();
    private ProxySpec.Tablist last;
    private long lastRound;

    Tablist(ProxyServer proxy, Router router, Settings settings, Supplier<LinkMessages.InstanceInfo> instance, LongSupplier clock) {
        this.proxy = proxy;
        this.router = router;
        this.settings = settings;
        this.instance = instance;
        this.clock = clock;
    }

    /** To be called every second. */
    synchronized void refresh() {
        var tablist = settings.look().tablist();
        long round = clock.getAsLong() / tablist.intervalSeconds();
        if (tablist.equals(last) && round == lastRound) {
            return;
        }
        last = tablist;
        lastRound = round;
        for (var player : proxy.getAllPlayers()) {
            if (!tablist.pages().isEmpty()) {
                show(player, tablist);
            } else if (shown.remove(player.getUniqueId())) {
                player.sendPlayerListHeaderAndFooter(Component.empty(), Component.empty());
            }
        }
    }

    @Subscribe
    public void onServer(ServerPostConnectEvent event) {
        var tablist = settings.look().tablist();
        if (!tablist.pages().isEmpty()) {
            show(event.getPlayer(), tablist);
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        shown.remove(event.getPlayer().getUniqueId());
    }

    static ProxySpec.Page page(ProxySpec.Tablist tablist, long seconds) {
        return tablist.pages().get((int) (seconds / tablist.intervalSeconds() % tablist.pages().size()));
    }

    private void show(Player player, ProxySpec.Tablist tablist) {
        var server = Travellers.currentServer(player);
        if (server == null) {
            return;
        }
        var page = page(tablist, clock.getAsLong());
        var tags = TagResolver.resolver(
            Placeholder.unparsed("player", player.getUsername()),
            Placeholder.unparsed("server", server),
            Placeholder.unparsed("group", router.server(server).map(BackendServer::group).orElse("")),
            Placeholder.unparsed("proxy", instance.get().name()),
            Placeholder.unparsed("online", String.valueOf(Math.max(proxy.getPlayerCount(), router.playersOnServers()))),
            Placeholder.unparsed("max", String.valueOf(proxy.getConfiguration().getShowMaxPlayers())),
            Placeholder.unparsed("ping", String.valueOf(Math.max(0, player.getPing()))));
        shown.add(player.getUniqueId());
        player.sendPlayerListHeaderAndFooter(settings.render(page.header(), tags), settings.render(page.footer(), tags));
    }
}
