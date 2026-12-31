package cloud.aether.proxy.velocity;

import cloud.aether.protocol.message.LinkMessages;
import cloud.aether.proxy.api.BackendServer;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.slf4j.Logger;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/** Applies the decisions of the {@link Router} to what happens on the proxy. */
final class RoutingListener {
    /** Group variable {@code forced-host.<host>} with the name of a group or server. */
    private static final String FORCED_HOST = "forced-host.";

    private static final Component CONNECTION_ERROR = Component.translatable("velocity.error.internal-server-connection-error");

    private final ProxyServer proxy;
    private final Router router;
    private final Travellers travellers;
    private final Settings settings;
    private final Supplier<LinkMessages.InstanceInfo> instance;
    private final Logger log;

    RoutingListener(ProxyServer proxy, Router router, Travellers travellers, Settings settings, Supplier<LinkMessages.InstanceInfo> instance, Logger log) {
        this.proxy = proxy;
        this.router = router;
        this.travellers = travellers;
        this.settings = settings;
        this.instance = instance;
        this.log = log;
    }

    @Subscribe(priority = 16_000)
    public void onLogin(LoginEvent event) {
        if (event.getResult().isAllowed() && instance.get().maintenance() && !event.getPlayer().hasPermission(Travellers.BYPASS)) {
            event.setResult(ResultedEvent.ComponentResult.denied(settings.text("message.maintenance")));
        }
    }

    @Subscribe(priority = 16_000)
    public void onChooseInitialServer(PlayerChooseInitialServerEvent event) {
        var player = event.getPlayer();
        var traveller = travellers.of(player);
        forcedHost(player).flatMap(target -> router.group(target).flatMap(g -> router.toGroup(g, traveller))
                .or(() -> router.server(target).filter(s -> router.isAvailable(s.name()))))
            .or(() -> router.initial(traveller)).flatMap(this::registered).ifPresent(server -> {
                router.assigned(Travellers.name(server));
                event.setInitialServer(server);
            });
        // Without an answer the servers of velocity.toml remain, if there are any.
        if (event.getInitialServer().isEmpty()) {
            var groups = router.initialGroups();
            if (!groups.isEmpty() && groups.stream().allMatch(router::isGroupInMaintenance)) {
                player.disconnect(groupMaintenance(groups.getFirst()));
                return;
            }
            log.warn("There is no server for {}: no running server in the initial groups {}", player.getUsername(), groups);
            player.disconnect(settings.text("message.no-server"));
        }
    }

    private Optional<String> forcedHost(Player player) {
        return player.getVirtualHost().map(address -> {
            var host = address.getHostString().toLowerCase(Locale.ROOT);
            return instance.get().attributes().get(FORCED_HOST + (host.endsWith(".") ? host.substring(0, host.length() - 1) : host));
        });
    }

    Optional<RegisteredServer> registered(BackendServer server) {
        return proxy.getServer(server.name());
    }

    @Subscribe(priority = 16_000)
    public void onPreConnect(ServerPreConnectEvent event) {
        var target = event.getResult().getServer().map(Travellers::name).orElse(null);
        var player = event.getPlayer();
        if (target != null && router.isInMaintenance(target) && !player.hasPermission(Travellers.BYPASS)) {
            event.setResult(ServerPreConnectEvent.ServerResult.denied());
            var text = maintenance(target);
            if (event.getPreviousServer() == null) {
                player.disconnect(text);
            } else {
                player.sendMessage(text);
            }
        }
    }

    @Subscribe(priority = 16_000)
    public void onKicked(KickedFromServerEvent event) {
        var player = event.getPlayer();
        var server = Travellers.name(event.getServer());
        // Velocity reports a lost connection like a kick, with a text of its own.
        var reason = event.getServerKickReason().filter(r -> !isConnectionError(r, player));
        boolean wasThere = server.equals(Travellers.currentServer(player));
        if (!wasThere && reason.isEmpty() && router.markUnavailable(server)) {
            log.warn("Server {} runs but cannot be reached from here; players are sent elsewhere until it answers", server);
        }
        if (event.kickedDuringServerConnect() && player.getCurrentServer().isPresent()) {
            // The player stays where they are and sees why the switch failed.
            return;
        }
        travellers.failed(player.getUniqueId(), server);
        // While the server is running, a kick from a place where players join is meant to remove them from the network.
        boolean removed = reason.isPresent() && wasThere && router.isAvailable(server) && router.isInitial(server);
        var target = removed ? Optional.<RegisteredServer>empty() : router.fallback(server, travellers.of(player)).flatMap(this::registered);
        if (target.isPresent()) {
            var name = Travellers.name(target.get());
            router.assigned(name);
            log.info("{} lost the connection to {} and is moved to {}", player.getUsername(), server, name);
            boolean kicked = reason.isPresent() && router.isAvailable(server);
            event.setResult(KickedFromServerEvent.RedirectPlayer.create(target.get(),
                kicked ? kicked(server, name, reason.get()) : moved(server, name)));
        } else if (router.isKnown(server) || event.getResult() instanceof KickedFromServerEvent.Notify) {
            event.setResult(KickedFromServerEvent.DisconnectPlayer.create(reason.orElseGet(() -> settings.text("message.no-server"))));
        }
        // Otherwise the result that Velocity has chosen stays: a server of velocity.toml, or the reason of the kick.
    }

    private static boolean isConnectionError(Component reason, Player player) {
        if (reason instanceof TranslatableComponent translatable && translatable.key().startsWith("velocity.error.")) {
            return true;
        }
        var locale = Optional.ofNullable(player.getEffectiveLocale()).orElse(Locale.ENGLISH);
        var plain = PlainTextComponentSerializer.plainText();
        return plain.serialize(reason).equals(plain.serialize(GlobalTranslator.render(CONNECTION_ERROR, locale)));
    }

    /** Text for players who may not be on a server because of maintenance. The one of its group comes first. */
    Component maintenance(String server) {
        return settings.render(router.message(server, "maintenance").orElseGet(() -> settings.template("message.server-maintenance")),
            Placeholder.unparsed("server", server));
    }

    Component groupMaintenance(String group) {
        return settings.render(router.groupMessage(group, "maintenance").orElseGet(() -> settings.template("message.server-maintenance")),
            Placeholder.unparsed("server", group));
    }

    /** Text for a player whose server is gone. */
    Component moved(String from, String to) {
        return settings.render(router.message(from, "moved").orElseGet(() -> settings.template("message.moved")),
            Placeholder.unparsed("server", to), Placeholder.unparsed("from", from));
    }

    private Component kicked(String from, String to, Component reason) {
        return settings.render(router.message(from, "kicked").orElseGet(() -> settings.template("message.kicked")),
            Placeholder.unparsed("server", from), Placeholder.unparsed("target", to), Placeholder.component("reason", reason));
    }

    /** Text for a player whose request to go to {@code target} failed. */
    Component unavailable(String target) {
        return settings.text("message.unavailable", target);
    }
}
