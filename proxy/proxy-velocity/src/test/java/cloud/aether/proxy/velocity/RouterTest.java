package cloud.aether.proxy.velocity;

import cloud.aether.api.model.RoutingSpec;
import cloud.aether.protocol.message.Backends;
import cloud.aether.proxy.api.BackendServer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RouterTest {
    private final AtomicLong clock = new AtomicLong();
    private final Strategies strategies = new Strategies(LoggerFactory.getLogger(RouterTest.class));
    private final Router router = new Router(strategies, clock::get);

    private static Backends.Backend server(String name, int players, double load, boolean maintenance) {
        return new Backends.Backend("id-" + name, name, name.substring(0, name.indexOf('-')), "127.0.0.1", 25565, players, 10, load, maintenance, "26.3");
    }

    private static Backends.GroupRoute group(String name, String strategy, boolean initial, int priority, boolean maintenance, String... fallback) {
        return new Backends.GroupRoute(name, new RoutingSpec(strategy, initial, priority, List.of(fallback)), maintenance);
    }

    private void network(List<Backends.GroupRoute> groups, Backends.Backend... servers) {
        router.apply(new Backends.Snapshot(1, List.of(servers), groups, null));
    }

    private static Router.Traveller player(boolean bypass, String... excluded) {
        return new Router.Traveller(UUID.randomUUID(), "Alex", null, bypass, Set.of(excluded));
    }

    private String route(String group) {
        return router.toGroup(group, player(false)).map(BackendServer::name).orElse(null);
    }

    @Test
    void strategiesChooseWithinAGroup() {
        var servers = new Backends.Backend[] {server("A-1", 5, 10, false), server("A-2", 2, 90, false), server("A-10", 3, 50, false)};
        network(List.of(group("A", RoutingSpec.LOWEST_PLAYERS, true, 0, false)), servers);
        assertThat(route("A")).isEqualTo("A-2");
        network(List.of(group("A", RoutingSpec.LEAST_LOADED, true, 0, false)), servers);
        assertThat(route("A")).isEqualTo("A-1");
        network(List.of(group("A", RoutingSpec.PRIORITY, true, 0, false)), servers);
        assertThat(route("A")).isEqualTo("A-1");
        network(List.of(group("A", RoutingSpec.ROUND_ROBIN, true, 0, false)), servers);
        assertThat(List.of(route("A"), route("A"), route("A"), route("A"))).containsExactly("A-1", "A-2", "A-10", "A-1");
    }

    @Test
    void customStrategiesAndTheirFailures() {
        network(List.of(group("A", "vip", true, 0, false)), server("A-1", 5, 0, false), server("A-2", 2, 0, false));
        assertThat(route("A")).as("falls back while nobody offers it").isEqualTo("A-2");
        strategies.register("vip", (servers, request) -> servers.stream().filter(s -> s.name().equals("A-1")).toList());
        assertThat(route("A")).isEqualTo("A-1");
        assertThatThrownBy(() -> strategies.register("vip", (s, r) -> s)).isInstanceOf(IllegalStateException.class);
        strategies.unregister("vip");
        strategies.register("vip", (servers, request) -> {
            throw new IllegalStateException("broken");
        });
        assertThat(route("A")).isEqualTo("A-2");
        assertThatThrownBy(() -> strategies.unregister(RoutingSpec.PRIORITY)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void playersOnTheirWayCountUntilTheServerReportsThem() {
        network(List.of(group("A", null, true, 0, false)), server("A-1", 0, 0, false), server("A-2", 1, 0, false));
        router.assigned("A-1");
        router.assigned("A-1");
        assertThat(route("A")).isEqualTo("A-2");
        clock.addAndGet(6_000_000_000L);
        assertThat(route("A")).isEqualTo("A-1");
    }

    @Test
    void maintenanceOfAGroupSendsItsPlayersAwayIfWanted() {
        var closed = new Backends.GroupRoute("A", RoutingSpec.defaults(), true, true, java.util.Map.of("maintenance", "Closed"));
        var stays = new Backends.GroupRoute("B", RoutingSpec.defaults(), true, false, null);
        network(List.of(closed, stays), server("A-1", 1, 0, true), server("B-1", 1, 0, true));
        assertThat(router.mustLeaveAnywhere()).isTrue();
        assertThat(router.mustLeave("A-1")).isTrue();
        assertThat(router.mustLeave("B-1")).isFalse();
        assertThat(router.message("A-1", "maintenance")).contains("Closed");
        assertThat(router.message("A-1", "moved")).isEmpty();
        assertThat(router.message("B-1", "maintenance")).isEmpty();
        // A single server that is in maintenance or about to be removed keeps its players.
        network(List.of(group("A", null, true, 0, false)), server("A-1", 1, 0, true));
        assertThat(router.mustLeaveAnywhere()).isFalse();
        assertThat(router.mustLeave("A-1")).isFalse();
    }

    @Test
    void neverSendsPlayersWhereTheyCannotJoin() {
        network(List.of(group("A", null, true, 0, false), group("B", null, false, 0, true)),
            server("A-1", 10, 0, false), server("A-2", 3, 0, true), server("A-3", 7, 0, false), server("A-4", 0, 0, false), server("B-1", 0, 0, false));
        assertThat(router.markUnavailable("A-4")).isTrue();
        assertThat(router.markUnavailable("A-4")).isFalse();
        assertThat(route("A")).as("full, maintenance and unreachable servers are left out").isEqualTo("A-3");
        assertThat(router.toGroup("A", player(false, "A-3"))).isEmpty();
        assertThat(router.toGroup("A", player(true, "A-3")).orElseThrow().name()).as("may enter maintenance").isEqualTo("A-2");
        assertThat(router.toGroup("A", player(true)).orElseThrow().name()).as("but prefers open servers").isEqualTo("A-3");
        assertThat(route("B")).isNull();
        assertThat(router.toGroup("B", player(true))).isPresent();
        assertThat(router.isInMaintenance("B-1")).isTrue();
        router.markAvailable("A-4");
        assertThat(route("A")).isEqualTo("A-4");
    }

    @Test
    void fallbackGroupsComeBeforeInitialGroups() {
        var groups = List.of(group("Lobby", null, true, 1, false), group("Premium", null, true, 5, false), group("Game", null, false, 0, false, "GameHub"),
            group("GameHub", null, false, 0, false));
        network(groups, server("Lobby-1", 0, 0, false), server("Lobby-2", 0, 0, false), server("Premium-1", 0, 0, false), server("Game-1", 0, 0, false),
            server("GameHub-1", 0, 0, false));
        assertThat(router.initial(player(false)).orElseThrow().name()).isEqualTo("Premium-1");
        assertThat(router.fallback("Game-1", player(false)).orElseThrow().name()).isEqualTo("GameHub-1");
        // The server is not part of the network any more; its group is still known.
        network(groups, server("Lobby-1", 0, 0, false), server("GameHub-1", 0, 0, false));
        assertThat(router.fallback("Game-1", player(false)).orElseThrow().name()).isEqualTo("GameHub-1");
        assertThat(router.fallback("Game-1", player(false, "GameHub-1")).orElseThrow().name()).isEqualTo("Lobby-1");
        assertThat(router.fallback("Lobby-1", player(false))).as("never back to the lost server").isEmpty();
    }
}
