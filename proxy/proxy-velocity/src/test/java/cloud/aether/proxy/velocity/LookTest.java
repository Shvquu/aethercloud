package cloud.aether.proxy.velocity;

import cloud.aether.api.model.ProxySpec;
import cloud.aether.api.model.RoutingSpec;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.config.ProxyConfig;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Texts from the controller, the tab list, and players who have to leave because of maintenance. */
class LookTest {
    @TempDir
    Path directory;
    private final ProxyServer proxy = mock(ProxyServer.class);
    private final Player player = mock(Player.class);
    private final Router router = new Router(new Strategies(LoggerFactory.getLogger(LookTest.class)), System::nanoTime);
    private Settings settings;

    @BeforeEach
    void network() throws IOException {
        settings = Settings.load(directory, LoggerFactory.getLogger(LookTest.class));
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getUsername()).thenReturn("Alex");
        when(proxy.getAllPlayers()).thenReturn(List.of(player));
        var config = mock(ProxyConfig.class);
        when(proxy.getConfiguration()).thenReturn(config);
        var here = registered("Game-1");
        var connection = mock(ServerConnection.class);
        when(connection.getServerInfo()).thenReturn(here.getServerInfo());
        when(player.getCurrentServer()).thenReturn(Optional.of(connection));
    }

    private RegisteredServer registered(String name) {
        var server = mock(RegisteredServer.class);
        when(server.getServerInfo()).thenReturn(new ServerInfo(name, new InetSocketAddress("127.0.0.1", 25565)));
        when(proxy.getServer(name)).thenReturn(Optional.of(server));
        return server;
    }

    private void apply(ProxySpec look, boolean proxyMaintenance, boolean gameMaintenance, boolean lobby, Map<String, String> messages) {
        var game = new Backends.Backend("g", "Game-1", "Game", "h", 1, 1, 10, 0, gameMaintenance, "26.3");
        var other = new Backends.Backend("l", "Lobby-1", "Lobby", "h", 2, 0, 10, 0, false, "26.3");
        var snapshot = new Backends.Snapshot(1, lobby ? List.of(game, other) : List.of(game),
            List.of(new Backends.GroupRoute("Game", RoutingSpec.defaults(), gameMaintenance, true, Map.of("maintenance", "<server> is being rebuilt")),
                new Backends.GroupRoute("Lobby", new RoutingSpec(null, true, 0, null), false)), null,
            List.of(new Backends.ProxyGroup("Proxy", look, proxyMaintenance, true, messages)));
        router.apply(snapshot);
        settings.apply(snapshot, "Proxy");
    }

    private static String plain(Component text) {
        return PlainTextComponentSerializer.plainText().serialize(text);
    }

    @Test
    void textsOfTheGroupComeBeforeThoseOfTheFile() {
        assertThat(plain(settings.text("message.moved", "Lobby-1"))).isEqualTo("You were moved to Lobby-1.");
        apply(null, false, false, true, Map.of("moved", "<red>Now on <server>"));
        assertThat(plain(settings.text("message.moved", "Lobby-1"))).isEqualTo("Now on Lobby-1");
        assertThat(plain(settings.text("message.unavailable", "X"))).isEqualTo("X is not available.");
        assertThat(plain(settings.render("§cold"))).as("refused by MiniMessage").isEqualTo("§cold");
    }

    @Test
    void theTabListShowsItsPagesInTurnAndDisappears() {
        var seconds = new AtomicLong(100);
        var tablist = new Tablist(proxy, router, settings, () -> new LinkMessages.InstanceInfo("i", "Proxy-1", "Proxy", "n", false, Map.of()), seconds::get);
        apply(null, false, false, true, null);
        tablist.refresh();
        verify(player, never()).sendPlayerListHeaderAndFooter(any(Component.class), any(Component.class));

        var pages = new ProxySpec.Tablist(10, List.of(new ProxySpec.Page("<player> on <server>", "<group> by <proxy>"), new ProxySpec.Page("Second", null)));
        apply(new ProxySpec(pages, null, null), false, false, true, null);
        tablist.refresh();
        seconds.set(109);
        tablist.refresh();
        var header = ArgumentCaptor.forClass(Component.class);
        var footer = ArgumentCaptor.forClass(Component.class);
        verify(player, times(1)).sendPlayerListHeaderAndFooter(header.capture(), footer.capture());
        assertThat(plain(header.getValue())).isEqualTo("Alex on Game-1");
        assertThat(plain(footer.getValue())).isEqualTo("Game by Proxy-1");
        seconds.set(110);
        tablist.refresh();
        verify(player, times(2)).sendPlayerListHeaderAndFooter(header.capture(), footer.capture());
        assertThat(plain(header.getValue())).isEqualTo("Second");

        apply(null, false, false, true, null);
        clearInvocations(player);
        tablist.refresh();
        verify(player).sendPlayerListHeaderAndFooter(Component.empty(), Component.empty());
    }

    @Test
    void maintenanceMovesPlayersOfAGroupAndDisconnectsThoseOfAProxy() {
        var travellers = new Travellers(System::nanoTime);
        var routing = new RoutingListener(proxy, router, travellers, settings, () -> null, LoggerFactory.getLogger(LookTest.class));
        var arrives = new AtomicBoolean();
        var target = registered("Lobby-1");
        var asked = new java.util.ArrayList<RegisteredServer>();
        var maintenance = new Maintenance(proxy, router, travellers, settings, routing, (p, server) -> {
            asked.add(server);
            return CompletableFuture.completedFuture(arrives.get());
        });
        var text = ArgumentCaptor.forClass(Component.class);

        apply(null, false, false, true, null);
        maintenance.enforce();
        assertThat(asked).isEmpty();

        apply(null, false, true, true, null);
        maintenance.enforce();
        assertThat(asked).containsExactly(target);
        verify(player, never()).sendMessage(any(Component.class));
        arrives.set(true);
        maintenance.enforce();
        assertThat(asked).as("tried again").hasSize(2);
        verify(player).sendMessage(text.capture());
        assertThat(plain(text.getValue())).isEqualTo("Game-1 is being rebuilt");

        when(player.hasPermission(Travellers.BYPASS)).thenReturn(true);
        maintenance.enforce();
        apply(null, true, true, true, null);
        maintenance.enforce();
        assertThat(asked).hasSize(2);
        verify(player, never()).disconnect(any());

        when(player.hasPermission(Travellers.BYPASS)).thenReturn(false);
        apply(null, false, true, false, null);
        maintenance.enforce();
        verify(player).disconnect(text.capture());
        assertThat(plain(text.getValue())).as("without another server").isEqualTo("Game-1 is being rebuilt");

        apply(null, true, false, true, Map.of("maintenance", "Back at eight"));
        maintenance.enforce();
        verify(player, times(2)).disconnect(text.capture());
        assertThat(plain(text.getValue())).isEqualTo("Back at eight");
    }
}
