package cloud.aether.controller.database;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.ApiTokenView;
import cloud.aether.api.model.CrashReport;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootState;
import cloud.aether.api.model.TemplateView;
import cloud.aether.api.model.UserView;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RepositoriesTest {
    private static TestDatabase test;
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MILLIS);

    @BeforeAll
    static void open() {
        test = new TestDatabase();
    }

    @AfterAll
    static void close() {
        test.close();
    }

    @Test
    void enrollmentTokensWorkOnce() {
        var roots = new RootRepository(test.database());
        roots.saveGroup("EU", "Europe");
        var root = new Root("root_1", "ROOT-01", "first", null, "203.0.113.1", "10.0.0.1", "fsn", "eu", 50.1, 8.6, List.of("ssd"), List.of("EU"), 5,
            RootState.ENABLED, RootLimits.defaults(), null, NOW, new Root.Node("node_1", null, null, 0, null, null));
        roots.insert(root);
        assertThat(roots.find("root-01")).contains(root);
        roots.saveEnrollmentToken("node_1", "old", NOW.plusSeconds(60));
        roots.saveEnrollmentToken("node_1", "new", NOW.plusSeconds(60));
        assertThat(roots.enroll("old", "key")).isEmpty();
        assertThat(roots.enroll("new", "key")).get().extracting(r -> r.node().publicKey()).isEqualTo("key");
        assertThat(roots.enroll("new", "attacker")).isEmpty();
        roots.updateFacts("root_1", "host", new HardwareInfo("Linux", "amd64", "cpu", 8, 1000, 2000, "21"));
        assertThat(roots.findByNode("node_1").orElseThrow().hardware().cpuCores()).isEqualTo(8);
        assertThat(roots.findGroups()).singleElement().extracting("roots").isEqualTo(1);
    }

    @Test
    void instancesKeepTheirFullState() {
        var groups = new GroupRepository(test.database());
        var spec = Json.read("{\"name\":\"Lobby\",\"minecraftVersion\":\"26.3\",\"minServers\":1}", GroupSpec.class);
        groups.insert(spec);
        assertThat(groups.find("LOBBY")).contains(spec);
        groups.saveScaling("Lobby", new GroupRepository.Scaling(3, NOW));
        assertThat(groups.scaling("Lobby")).contains(new GroupRepository.Scaling(3, NOW));

        var instances = new InstanceRepository(test.database());
        var instance = new Instance("srv_1", "Lobby-1", InstanceKind.SERVER, "Lobby", SoftwareType.PAPER, "26.3", null, false, InstanceState.PENDING,
            Instance.Desired.RUNNING, false, false, 0, 1024, 1280, 2, 1024, 0, null, null, NOW, null, null, NOW);
        instances.save(instance);
        var changed = instance.withState(InstanceState.CRASHED, NOW.plusSeconds(1)).withFailure(2, "boom", NOW.plusSeconds(9));
        instances.save(changed);
        assertThat(instances.find("lobby-1")).contains(changed);
        instances.insertCrash(new CrashReport("crash_1", "srv_1", "Lobby-1", "Lobby", null, 1, "boom", List.of("line"), NOW));
        assertThat(instances.findCrashes("srv_1", 5)).hasSize(1);
        assertThat(instances.findCrashes(null, 5)).hasSize(1);
        assertThat(instances.delete("srv_1")).isTrue();
    }

    @Test
    void templatesVersionsAndAlerts() {
        var templates = new TemplateRepository(test.database());
        templates.save(new TemplateView("Base", TemplateView.TemplateScope.GROUP, null, TemplateView.TemplateStorage.CENTRAL, null, null,
            List.of("*.log"), Map.of("motd", "hi"), null, null));
        templates.addVersion("Base", new TemplateView.Version(1, "aa", 10, 1, null, "first", "me", null));
        templates.addVersion("Base", new TemplateView.Version(2, "bb", 10, 1, null, null, "me", null));
        templates.activate("Base", 1);
        var loaded = templates.find("Base").orElseThrow();
        assertThat(loaded.activeVersion()).isEqualTo(1);
        assertThat(loaded.versions()).extracting(TemplateView.Version::version).containsExactly(2, 1);

        var alerts = new AlertRepository(test.database());
        var alert = new AlertView("a1", "rule", AlertView.Severity.WARNING, "root", "r", "R", "m", NOW, null);
        assertThat(alerts.open(alert)).isTrue();
        assertThat(alerts.open(new AlertView("a2", "rule", AlertView.Severity.WARNING, "root", "r", "R", "m", NOW, null))).isFalse();
        assertThat(alerts.resolve("rule", "r")).isPresent();
        assertThat(alerts.resolve("rule", "r")).isEmpty();
        assertThat(alerts.findRecent(10)).hasSize(1);
    }

    @Test
    void accountsSessionsAndTokens() {
        var accounts = new AccountRepository(test.database());
        accounts.saveUser(new UserView("usr_1", "Admin", null, List.of("administrator"), true, NOW, null), "hash");
        assertThat(accounts.administrators()).isEqualTo(1);
        assertThat(accounts.user("ADMIN").orElseThrow().roles()).containsExactly("administrator");
        accounts.insertSession(new AccountRepository.Session("s1", "usr_1", "agent", "::1", NOW, NOW, NOW.plusSeconds(60)), "h1");
        accounts.insertSession(new AccountRepository.Session("s2", "usr_1", "agent", "::1", NOW, NOW, NOW.minusSeconds(1)), "h2");
        assertThat(accounts.sessionByHash("h1")).isPresent();
        assertThat(accounts.sessionByHash("h2")).isEmpty();
        accounts.insertToken(new ApiTokenView("t1", "ci", null, List.of("system.read"), List.of(), NOW, null, null, null, null), "usr_1", "th");
        assertThat(accounts.tokenByHash("th").orElseThrow().view().owner()).isEqualTo("Admin");
        accounts.revokeToken("t1");
        assertThat(accounts.tokenByHash("th")).isEmpty();
    }

    @Test
    void metricsAreDownsampledAndPlayersTracked() {
        var metrics = new MetricsRepository(test.database());
        var bin = Instant.ofEpochSecond(Instant.now().getEpochSecond() / 300 * 300 - 300);
        metrics.insert(bin, List.of(new MetricsRepository.Sample("root", "r", 10.0, null, null, null, null, null, 1.0, null)));
        metrics.insert(bin.plusSeconds(15), List.of(new MetricsRepository.Sample("root", "r", 30.0, null, null, null, null, null, 3.0, null)));
        metrics.downsample(MetricsRepository.RAW_STEP, 300);
        metrics.downsample(MetricsRepository.RAW_STEP, 300);
        assertThat(metrics.query("root", "r", 300, bin.minusSeconds(1), Instant.now()).points()).singleElement()
            .satisfies(p -> assertThat(p.values()).isEqualTo(Map.of("cpu", 20.0, "players", 2.0)));
        metrics.deleteOlderThan(MetricsRepository.RAW_STEP, Duration.ZERO);
        assertThat(metrics.query("root", "r", 15, bin.minusSeconds(1), Instant.now()).points()).isEmpty();

        var players = new PlayerRepository(test.database());
        var uuid = UUID.randomUUID();
        players.open(new PlayerView(uuid, "Steve", "p", "Proxy-1", null, null, NOW));
        players.moved(uuid, "Lobby-1");
        assertThat(players.findOpen()).singleElement().extracting(PlayerView::serverName).isEqualTo("Lobby-1");
        players.close(uuid, NOW.plusSeconds(5));
        assertThat(players.history(null, "steve", 10)).singleElement().extracting("disconnectedAt").isEqualTo(NOW.plusSeconds(5));
        assertThat(players.findOpen()).isEmpty();
    }

    @Test
    void auditPagesAndModuleDocuments() {
        var audit = new AuditRepository(test.database());
        for (int i = 0; i < 5; i++) {
            audit.append("kim", "user", "::1", "groups.update", "Lobby", true, Map.of("i", i));
        }
        var first = audit.find("kim", "groups", null, 3);
        assertThat(first.items()).hasSize(3);
        assertThat(audit.find("kim", null, Long.valueOf(first.next()), 3).items()).hasSize(2);

        var modules = new ModuleRepository(test.database());
        for (int i = 0; i < 5; i++) {
            modules.saveDocument("m", "log", "k" + i, Json.tree(Map.of("i", i)));
        }
        modules.trimDocuments("m", "log", 2);
        assertThat(modules.documents("m", "log")).containsOnlyKeys("k3", "k4");
    }

    @Test
    void onlyOneControllerLeadsAndEpochsIncrease() {
        try (var first = new LeaderElection(test.database(), "c1"); var second = new LeaderElection(test.database(), "c2")) {
            assertThat(first.tryAcquire()).isTrue();
            assertThat(second.tryAcquire()).isFalse();
            assertThat(first.isStillLeader()).isTrue();
            long epoch = first.epoch();
            first.close();
            assertThat(first.isStillLeader()).isFalse();
            assertThat(second.tryAcquire()).isTrue();
            assertThat(second.epoch()).isEqualTo(epoch + 1);
        }
    }
}
