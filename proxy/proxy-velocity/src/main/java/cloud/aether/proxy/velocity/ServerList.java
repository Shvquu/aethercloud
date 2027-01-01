package cloud.aether.proxy.velocity;

import cloud.aether.api.model.ProxySpec;
import cloud.aether.protocol.message.LinkMessages;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/** What players see of this proxy in their list of servers. */
final class ServerList {
    /** No game has this protocol version, which makes it show the version text instead of the number of players. */
    private static final int NO_PROTOCOL = -1;

    private final ProxyServer proxy;
    private final Router router;
    private final Settings settings;
    private final Supplier<LinkMessages.InstanceInfo> instance;

    ServerList(ProxyServer proxy, Router router, Settings settings, Supplier<LinkMessages.InstanceInfo> instance) {
        this.proxy = proxy;
        this.router = router;
        this.settings = settings;
        this.instance = instance;
    }

    @Subscribe(priority = 16_000)
    public void onPing(ProxyPingEvent event) {
        var builder = event.getPing().asBuilder();
        int players = Math.max(proxy.getPlayerCount(), router.playersOnServers());
        if (settings.networkPlayersInPing()) {
            builder.onlinePlayers(players);
        }
        var look = settings.look();
        boolean maintenance = instance.get().maintenance();
        if (maintenance && look.maintenanceMotd().isEmpty() && settings.has("ping.maintenance")) {
            builder.description(settings.text("ping.maintenance"));
        } else {
            var entries = maintenance && !look.maintenanceMotd().isEmpty() ? look.maintenanceMotd() : look.motd();
            if (!entries.isEmpty()) {
                apply(builder, any(entries), players);
            }
        }
        event.setPing(builder.build());
    }

    private static ProxySpec.Motd any(List<ProxySpec.Motd> entries) {
        return entries.get(ThreadLocalRandom.current().nextInt(entries.size()));
    }

    private void apply(ServerPing.Builder builder, ProxySpec.Motd motd, int players) {
        var tags = TagResolver.resolver(
            Placeholder.unparsed("proxy", instance.get().name()),
            Placeholder.unparsed("online", String.valueOf(players)),
            Placeholder.unparsed("max", String.valueOf(proxy.getConfiguration().getShowMaxPlayers())));
        builder.description(Component.text().append(settings.render(motd.firstLine(), tags)).append(Component.newline())
            .append(settings.render(motd.secondLine(), tags)).build());
        // The game knows only the old color codes in these two places.
        var old = LegacyComponentSerializer.legacySection();
        if (motd.version() != null) {
            builder.version(new ServerPing.Version(NO_PROTOCOL, old.serialize(settings.render(motd.version(), tags))));
        }
        if (!motd.hover().isEmpty()) {
            builder.clearSamplePlayers();
            builder.samplePlayers(motd.hover().stream().map(line -> new ServerPing.SamplePlayer(old.serialize(settings.render(line, tags)), new UUID(0, 0)))
                .toArray(ServerPing.SamplePlayer[]::new));
        }
    }
}
