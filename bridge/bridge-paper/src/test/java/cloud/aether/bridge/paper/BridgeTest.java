package cloud.aether.bridge.paper;

import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.RoutingSpec;
import cloud.aether.bridge.api.event.AetherEvent;
import cloud.aether.bridge.api.event.ServerOfflineEvent;
import cloud.aether.bridge.api.event.ServerOnlineEvent;
import cloud.aether.bridge.api.event.ServerStoppingEvent;
import cloud.aether.bridge.api.event.ServerUpdatedEvent;
import cloud.aether.link.PlayerChannel;
import cloud.aether.protocol.message.Backends;
import cloud.aether.protocol.message.LinkMessages;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BridgeTest {
    private final List<AetherEvent> fired = new ArrayList<>();
    private final Subscriptions subscriptions = new Subscriptions();
    private final BridgeEvents events = new BridgeEvents(LoggerFactory.getLogger(BridgeTest.class), subscriptions, Runnable::run);
    private final BridgeServers servers = new BridgeServers(() -> new LinkMessages.InstanceInfo("srv_1", "Lobby-1", "Lobby", "eu-1", true, Map.of("mode", "duels")),
        () -> new LinkMessages.Status(7, 50, 20.0, 2.0, 0, 0), "1.21.11", fired::add);

    private static Backends.Backend server(String id, String name, int players) {
        return new Backends.Backend(id, name, name.replaceAll("-.*", ""), "10.0.0.1", 25565, players, 100, 30, false, "26.3");
    }

    private static Backends.Snapshot network(Backends.Backend... servers) {
        return new Backends.Snapshot(1, List.of(servers), List.of(new Backends.GroupRoute("Lobby", RoutingSpec.defaults(), false),
            new Backends.GroupRoute("Game", RoutingSpec.defaults(), false)), null);
    }

    @Test
    void knowsTheNetworkAndItself() {
        assertThat(servers.getCurrentServer().name()).as("before the first connection").isEqualTo("Lobby-1");
        servers.apply(network(server("srv_1", "Lobby-1", 5), server("srv_2", "Lobby-2", 1)));
        var me = servers.getCurrentServer();
        assertThat(me.players()).as("the own numbers are current").isEqualTo(7);
        assertThat(me.load()).isEqualTo(30);
        assertThat(me.maintenance()).isTrue();
        assertThat(servers.getMetadata()).containsEntry("mode", "duels");
        assertThat(servers.getServers("lobby")).hasSize(2);
        assertThat(servers.getServer("LOBBY-2")).isPresent();
        assertThat(servers.getServer("srv_2")).isPresent();
        assertThat(servers.getGroups()).containsExactly("Lobby", "Game");
        assertThat(fired).hasSize(2).allMatch(e -> e instanceof ServerOnlineEvent);
        fired.clear();
        servers.apply(network(server("srv_1", "Lobby-1", 5), server("srv_3", "Game-1", 0)));
        assertThat(fired).hasSize(2);
        assertThat(((ServerOfflineEvent) fired.get(0)).server().name()).isEqualTo("Lobby-2");
        assertThat(((ServerOnlineEvent) fired.get(1)).server().name()).isEqualTo("Game-1");
        fired.clear();
        servers.apply(network(server("srv_1", "Lobby-1", 6), server("srv_3", "Game-1", 0)));
        assertThat(fired).singleElement().satisfies(e -> assertThat(((ServerUpdatedEvent) e).previous().players()).isEqualTo(5));
    }

    @Test
    void deliversEventsInOrderWithoutHoldingUpOthers() throws Exception {
        var release = new CountDownLatch(1);
        var slow = new LinkedBlockingQueue<String>();
        var quick = new LinkedBlockingQueue<String>();
        events.subscribe(ServerStoppingEvent.class, e -> {
            try {
                release.await();
            } catch (InterruptedException x) {
                return;
            }
            slow.add(e.reason());
        });
        events.subscribe(AetherEvent.class, e -> {
            throw new IllegalStateException("a broken plugin");
        });
        var subscription = events.subscribe(AetherEvent.class, e -> quick.add(e.toString()));
        var sync = new ArrayList<AetherEvent>();
        events.subscribeSync(ServerStoppingEvent.class, sync::add);
        events.fire(new ServerStoppingEvent("1"));
        events.fire(new ServerStoppingEvent("2"));
        assertThat(quick.poll(5, TimeUnit.SECONDS)).contains("1");
        assertThat(quick.poll(5, TimeUnit.SECONDS)).contains("2");
        assertThat(slow).isEmpty();
        release.countDown();
        assertThat(slow.poll(5, TimeUnit.SECONDS)).isEqualTo("1");
        assertThat(slow.poll(5, TimeUnit.SECONDS)).isEqualTo("2");
        assertThat(sync).hasSize(2);
        subscription.close();
        events.fire(new ServerStoppingEvent("3"));
        assertThat(slow.poll(5, TimeUnit.SECONDS)).isEqualTo("3");
        assertThat(quick).isEmpty();
    }

    interface Economy {
        int balance();
    }

    @Test
    void servicesAndSubscriptionsEndWithTheirPlugin() {
        var services = new BridgeServices(subscriptions);
        var later = services.whenAvailable(Economy.class);
        assertThat(services.get(Economy.class)).isEmpty();
        services.register(Economy.class, () -> 5);
        assertThat(later.join().balance()).isEqualTo(5);
        assertThatThrownBy(() -> services.register(Economy.class, () -> 6)).isInstanceOf(IllegalStateException.class);
        subscriptions.closeOwnedBy(getClass().getClassLoader());
        assertThat(services.get(Economy.class)).isEmpty();
        services.register(Economy.class, () -> 6);
        assertThat(services.get(Economy.class).orElseThrow().balance()).isEqualTo(6);
    }

    @Test
    void requestsToTheProxySurviveTheTrip() throws IOException {
        var request = new PlayerChannel(PlayerChannel.Action.GROUP, "Spiele-Ü");
        assertThat(PlayerChannel.decode(request.encode())).isEqualTo(request);
        assertThatThrownBy(() -> PlayerChannel.decode(new byte[] {1, 0, 3, 'x', 'y', 'z'})).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> PlayerChannel.decode(new byte[0])).isInstanceOf(IOException.class);
    }

    @Test
    void showsMessagesWithAndWithoutMarkup() {
        var player = org.mockito.Mockito.mock(Audience.class);
        Messages.show(player, new PlayerMessage("<red>Hello", null, new PlayerMessage.Title(null, "Below", 0, 2_000, 0)));
        org.mockito.Mockito.verify(player).sendMessage(Component.text("Hello", NamedTextColor.RED));
        org.mockito.Mockito.verify(player).showTitle(Title.title(Component.empty(), Component.text("Below"),
            Title.Times.times(Duration.ZERO, Duration.ofSeconds(2), Duration.ZERO)));
        // Legacy codes are refused by MiniMessage and must not hide the text.
        Messages.show(player, PlayerMessage.actionBar("\u00a7cOld"));
        org.mockito.Mockito.verify(player).sendActionBar(Component.text("\u00a7cOld"));
        org.mockito.Mockito.verifyNoMoreInteractions(player);
    }
}
