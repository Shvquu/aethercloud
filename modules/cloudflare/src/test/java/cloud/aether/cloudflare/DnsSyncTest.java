package cloud.aether.cloudflare;

import cloud.aether.cloudflare.Status.Health;
import cloud.aether.cloudflare.Status.State;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Json;
import cloud.aether.module.testing.TestModuleContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;

import static cloud.aether.module.testing.TestModuleContext.proxy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The complete path from a policy to the records at Cloudflare, against {@link FakeCloudflare}. */
class DnsSyncTest {
    private static final String ZONE = "example.com";

    private final FakeCloudflare cloudflare = new FakeCloudflare(ZONE, "example.net");
    private TestModuleContext context;
    private Accounts accounts;
    private Prober prober;
    private ChangeLog log;
    private DnsSync dns;
    private CloudflareApi api;
    private Resolver resolver;

    @BeforeEach
    void start() {
        start("");
    }

    private void start(String extra) {
        var previous = context;
        context = new TestModuleContext("{\"apiUrl\":\"" + cloudflare.apiUrl() + "\",\"resolverUrl\":\"" + cloudflare.resolverUrl() + "\"" + extra + "}");
        if (previous != null) {
            context.stored.putAll(previous.stored);
            context.proxies.addAll(previous.proxies);
        }
        var settings = context.config(Settings.class);
        api = new CloudflareApi(settings.apiUrl(), Duration.ofMillis(5));
        resolver = new Resolver(settings.resolverUrl());
        accounts = new Accounts(context, api);
        prober = new Prober();
        log = new ChangeLog(context.documents("changes"), settings.changeLogSize());
        dns = new DnsSync(context, settings, accounts, api, resolver, prober, log);
        if (accounts.views().isEmpty()) {
            accounts.add("Main", FakeCloudflare.TOKEN);
        }
    }

    @AfterEach
    void stop() {
        api.close();
        resolver.close();
        cloudflare.close();
    }

    private static RecordPolicy policy(String fields) {
        return Json.read("{\"zone\":\"" + ZONE + "\",\"name\":\"play.example.com\"," + fields + "}", RecordPolicy.class);
    }

    private String create(String fields) {
        return dns.create(policy(fields), "admin").policy().id();
    }

    private State state(String id) {
        return dns.view(id).status().state();
    }

    private List<String> records() {
        return cloudflare.records(ZONE);
    }

    private long writes() {
        return cloudflare.requests.stream().filter(r -> !r.startsWith("GET")).count();
    }

    // ---- fixed values ----------------------------------------------------------------------------------------------

    @Test
    void createsChangesAndDeletesRecordsOfEveryType() {
        var a = create("\"type\":\"A\",\"values\":[\"203.0.113.1\",\"203.0.113.2\"]");
        create("\"name\":\"play.example.com\",\"type\":\"AAAA\",\"values\":[\"2001:db8::1\"]");
        create("\"name\":\"panel.example.com\",\"type\":\"CNAME\",\"values\":[\"host.example.net\"],\"purpose\":\"DASHBOARD\",\"proxied\":true");
        create("\"name\":\"old.example.com\",\"type\":\"SRV\",\"values\":[\"play.example.com:25566\"],\"priority\":1,\"weight\":5");
        create("\"name\":\"example.com\",\"type\":\"TXT\",\"values\":[\"a \\\"quoted\\\" text\"]");
        assertThat(records()).containsExactly("SRV _minecraft._tcp.old.example.com 5\t25566\tplay.example.com", "TXT example.com \"a \\\"quoted\\\" text\"",
            "CNAME panel.example.com host.example.net", "A play.example.com 203.0.113.1", "A play.example.com 203.0.113.2", "AAAA play.example.com 2001:db8::1");
        assertThat(cloudflare.rawRecords(ZONE)).allMatch(r -> r.path("comment").asString().startsWith("managed-by:aether cloud="));

        // Everything is in place now, so another comparison writes nothing.
        long before = writes();
        dns.requestFullSync();
        dns.tick();
        assertThat(writes()).isEqualTo(before);
        assertThat(dns.views()).allMatch(v -> v.status().state() == State.SYNCED);

        dns.change(a, policy("\"type\":\"A\",\"ttl\":120,\"values\":[\"203.0.113.1\",\"203.0.113.3\"]"), "admin");
        assertThat(records()).contains("A play.example.com 203.0.113.1", "A play.example.com 203.0.113.3").doesNotContain("A play.example.com 203.0.113.2");
        assertThat(cloudflare.rawRecords(ZONE).stream().filter(r -> r.path("type").asString().equals("A"))).allMatch(r -> r.path("ttl").asInt() == 120);

        dns.delete(a, false, "admin");
        assertThat(records()).hasSize(4).noneMatch(r -> r.startsWith("A "));
        assertThat(dns.views()).hasSize(4);
        assertThat(log.latest(100, a)).extracting(e -> e.action().name()).contains("CREATE", "UPDATE", "DELETE");
        assertThat(log.latest(1, a).getFirst()).satisfies(e -> {
            assertThat(e.actor()).isEqualTo("admin");
            assertThat(e.before()).startsWith("203.0.113.");
        });
    }

    @Test
    void replacesAnAddressByACname() {
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        dns.change(id, policy("\"type\":\"CNAME\",\"values\":[\"host.example.net\"]"), "admin");
        assertThat(records()).containsExactly("CNAME play.example.com host.example.net");
    }

    @Test
    void repairsWhatSomebodyChangedByHand() {
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        var record = cloudflare.rawRecords(ZONE).iterator().next().path("id").asString();
        cloudflare.edit(ZONE, record, "content", "198.51.100.9");
        dns.requestFullSync();
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1");
        assertThat(state(id)).isEqualTo(State.SYNCED);
    }

    // ---- records of others -----------------------------------------------------------------------------------------

    @Test
    void neverTouchesRecordsOfOthers() {
        cloudflare.add(ZONE, "A", "example.com", "198.51.100.1", "");
        cloudflare.add(ZONE, "MX", "example.com", "mail.example.net", "");
        cloudflare.add(ZONE, "TXT", "play.example.com", "\"site-verification\"", null);
        cloudflare.add(ZONE, "A", "play.example.com", "198.51.100.2", "managed-by:aether cloud=0123456789 record=abcdefghjk");
        cloudflare.add(ZONE, "A", "other.example.com", "198.51.100.3", "about managed-by:aether");
        var before = List.copyOf(records());
        var txt = create("\"type\":\"TXT\",\"values\":[\"hello\"]");
        var conflicting = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        assertThat(state(conflicting)).isEqualTo(State.CONFLICT);
        assertThat(dns.view(conflicting).status().conflicts()).singleElement().asString().contains("another AETHER policy");
        assertThat(context.alerts).containsKey("dns-conflict");
        dns.delete(conflicting, false, "admin");
        dns.delete(txt, false, "admin");
        assertThat(records()).isEqualTo(before);
        assertThat(context.alerts).isEmpty();
        assertThat(dns.records(accounts.findZone(ZONE))).extracting(DnsSync.Listed::owner)
            .containsOnly(DnsSync.Listed.Owner.FOREIGN, DnsSync.Listed.Owner.OTHER_INSTALLATION);
    }

    @Test
    void takesOverRecordsOnlyWhenAsked() {
        cloudflare.add(ZONE, "A", "play.example.com", "198.51.100.2", "made by hand");
        cloudflare.add(ZONE, "A", "play.example.com", "203.0.113.1", "");
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        assertThat(state(id)).isEqualTo(State.CONFLICT);
        assertThat(records()).hasSize(2);
        assertThat(dns.adopt(id, true, "admin")).hasSize(2);
        assertThat(records()).hasSize(2);
        assertThat(state(id)).isEqualTo(State.CONFLICT);
        dns.adopt(id, false, "admin");
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1");
        assertThat(state(id)).isEqualTo(State.SYNCED);
    }

    @Test
    void canLeaveRecordsBehindWhenAPolicyIsDeleted() {
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        dns.delete(id, true, "admin");
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1");
        assertThat(dns.records(accounts.findZone(ZONE))).singleElement().satisfies(r -> assertThat(r.owner()).isEqualTo(DnsSync.Listed.Owner.FOREIGN));
        assertThat(dns.views()).isEmpty();
    }

    @Test
    void checksTheMarkerAgainRightBeforeAChange() {
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        var record = cloudflare.rawRecords(ZONE).iterator().next().path("id").asString();
        // Between listing and deleting, somebody takes the record over. The fake can't interleave, so the plan is executed late.
        var zone = accounts.findZone(ZONE);
        cloudflare.edit(ZONE, record, "comment", "mine now");
        dns.delete(id, false, "admin");
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1");
        assertThatThrownBy(() -> dns.deleteOrphan(zone, record, "admin")).hasMessageContaining("left behind");
    }

    @Test
    void findsAndDeletesOrphans() {
        create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        context.stored.get("records").clear();
        var listed = dns.records(accounts.findZone(ZONE)).getFirst();
        assertThat(listed.owner()).isEqualTo(DnsSync.Listed.Owner.ORPHAN);
        dns.deleteOrphan(accounts.findZone(ZONE), listed.record().id(), "admin");
        assertThat(records()).isEmpty();
    }

    // ---- proxies ---------------------------------------------------------------------------------------------------

    @Test
    void followsTheProxiesOfAGroup() {
        context.proxies.addAll(List.of(proxy("Proxy-1", "203.0.113.1", 25565), proxy("Proxy-2", "203.0.113.2", 25565), proxy("Proxy-3", "10.0.0.3", 25565),
            proxy("Proxy-4", "203.0.113.4", 25577), proxy("Proxy-5", "node.example.net", 25565), proxy("Proxy-6", "2001:db8::6", 25565)));
        var id = create("\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"withdrawDelaySeconds\":0");
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1", "A play.example.com 203.0.113.2");
        assertThat(dns.view(id).status().notes()).hasSize(4).noneMatch(n -> n.contains("10.0.0.3")).anyMatch(n -> n.contains("port 25577")).anyMatch(n -> n.contains("host name"))
            .anyMatch(n -> n.contains("no IPv4"));

        context.proxies.removeIf(p -> p.name().equals("Proxy-1"));
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.2");
        assertThat(log.latest(1, id).getFirst().actor()).isEqualTo(ChangeLog.AUTOMATIC);
        assertThat(context.events).anyMatch(e -> e.startsWith("DnsChanged") && e.contains("203.0.113.1"));

        // Nothing is left: by default the last record stays, so that players find the network as soon as it is back.
        context.proxies.clear();
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.2");
        assertThat(state(id)).isEqualTo(State.HOLDING);
        assertThat(context.alerts).containsKey("dns-empty");

        context.proxies.add(proxy("Proxy-7", "203.0.113.7", 25565));
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.7");
        assertThat(state(id)).isEqualTo(State.SYNCED);
        assertThat(context.alerts).isEmpty();
    }

    @Test
    void asksCloudflareOnlyWhenSomethingChanged() {
        context.proxies.add(proxy("Proxy-1", "203.0.113.1", 25565));
        create("\"type\":\"A\",\"proxyGroup\":\"Proxy\"");
        dns.tick();
        int before = cloudflare.requests.size();
        for (int i = 0; i < 20; i++) {
            dns.tick();
        }
        assertThat(cloudflare.requests).hasSize(before);
    }

    @Test
    void waitsBeforeWithdrawingAProxyThatRestarts() throws Exception {
        context.proxies.addAll(List.of(proxy("Proxy-1", "203.0.113.1", 25565), proxy("Proxy-2", "203.0.113.2", 25565)));
        var id = create("\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"withdrawDelaySeconds\":1");
        var gone = context.proxies.removeFirst();
        dns.tick();
        assertThat(records()).hasSize(2);
        assertThat(dns.view(id).status().state()).isEqualTo(State.SYNCED);
        context.proxies.add(gone);
        dns.tick();
        context.proxies.remove(gone);
        Thread.sleep(1100);
        dns.tick();
        assertThat(records()).as("the delay starts again after the proxy was back").hasSize(2);
        Thread.sleep(1100);
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.2");
    }

    @Test
    void removesOrReplacesEverythingWhenAskedTo() {
        context.proxies.add(proxy("Proxy-1", "203.0.113.1", 25565));
        create("\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"withdrawDelaySeconds\":0,\"whenEmpty\":\"REMOVE\"");
        create("\"name\":\"eu.example.com\",\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"withdrawDelaySeconds\":0,\"whenEmpty\":\"FALLBACK\",\"fallback\":[\"198.51.100.7\"]");
        context.proxies.clear();
        dns.tick();
        assertThat(records()).containsExactly("A eu.example.com 198.51.100.7");
        assertThat(context.alerts).containsKey("dns-empty");
        context.proxies.add(proxy("Proxy-1", "203.0.113.1", 25565));
        dns.tick();
        assertThat(records()).containsExactly("A eu.example.com 203.0.113.1", "A play.example.com 203.0.113.1");
        assertThat(context.alerts).isEmpty();
    }

    @Test
    void publishesPortsWithServiceRecords() {
        context.proxies.addAll(List.of(proxy("EU_Proxy-1", "203.0.113.1", 25570), proxy("EU_Proxy-2", "2001:db8::2", 25571), proxy("EU_Proxy-3", "node.example.net", 25572)));
        var id = create("\"type\":\"SRV\",\"proxyGroup\":\"Proxy\",\"withdrawDelaySeconds\":0");
        assertThat(records()).containsExactly("SRV _minecraft._tcp.play.example.com 0\t25570\teu-proxy-1.play.example.com",
            "SRV _minecraft._tcp.play.example.com 0\t25571\teu-proxy-2.play.example.com", "SRV _minecraft._tcp.play.example.com 0\t25572\tnode.example.net",
            "A eu-proxy-1.play.example.com 203.0.113.1", "AAAA eu-proxy-2.play.example.com 2001:db8::2");
        // The proxy moves to another root: same name, other address and port.
        context.proxies.set(0, proxy("EU_Proxy-1", "203.0.113.9", 25575));
        context.proxies.remove(1);
        context.proxies.add(proxy("EU_Proxy-4", "203.0.113.4", 25574));
        dns.tick();
        assertThat(log.latest(3, id)).as("newest first: no moment in which a service record points to nothing").extracting(ChangeLog.Entry::target)
            .containsExactly("AAAA eu-proxy-2.play.example.com", "SRV _minecraft._tcp.play.example.com", "SRV _minecraft._tcp.play.example.com");
        context.proxies.removeLast();
        dns.tick();
        assertThat(records()).containsExactly("SRV _minecraft._tcp.play.example.com 0\t25572\tnode.example.net",
            "SRV _minecraft._tcp.play.example.com 0\t25575\teu-proxy-1.play.example.com", "A eu-proxy-1.play.example.com 203.0.113.9");
        dns.delete(id, false, "admin");
        assertThat(records()).isEmpty();
    }

    @Test
    void keepsTheChosenProxiesWhileTheyWork() {
        context.proxies.addAll(List.of(proxy("Proxy-1", "203.0.113.1", 25565), proxy("Proxy-2", "203.0.113.2", 25565)));
        create("\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"maxValues\":1,\"withdrawDelaySeconds\":0");
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1");
        // Another proxy is the better choice now, which alone is no reason to change DNS.
        context.proxies.add(context.proxies.removeFirst());
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1");
        context.proxies.removeLast();
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.2");
    }

    @Test
    void withdrawsAddressesThatRefuseConnections() throws Exception {
        api.close();
        start(",\"allowPrivateAddresses\":true");
        try (var up = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            create("\"type\":\"A\",\"values\":[\"127.0.0.1\",\"127.0.0.2\"],\"probe\":true,\"port\":" + up.getLocalPort() + ",\"withdrawDelaySeconds\":0");
            assertThat(records()).hasSize(2);
            assertThat(prober.probe(dns.probed())).as("one failure is not enough").isFalse();
            assertThat(prober.probe(dns.probed())).isTrue();
            dns.tick();
            assertThat(records()).containsExactly("A play.example.com 127.0.0.1");
        }
    }

    // ---- dry run, failures, health ---------------------------------------------------------------------------------

    @Test
    void dryRunNeverWrites() {
        api.close();
        start(",\"dryRun\":true");
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        assertThat(state(id)).isEqualTo(State.PENDING);
        assertThat(dns.view(id).status().pending()).singleElement().satisfies(c -> assertThat(c.action()).isEqualTo(Change.Action.CREATE));
        dns.delete(id, false, "admin");
        assertThat(writes()).isZero();
        assertThat(log.latest(10, null)).isEmpty();
        assertThat(dns.views()).isEmpty();
    }

    @Test
    void previewsWithoutStoringAnything() {
        cloudflare.add(ZONE, "CNAME", "play.example.com", "old.example.net", "");
        var plan = dns.preview(policy("\"type\":\"A\",\"values\":[\"203.0.113.1\"]"));
        assertThat(plan.conflicts()).singleElement().asString().contains("CNAME record play.example.com");
        assertThat(plan.changes()).isEmpty();
        assertThat(dns.preview(policy("\"name\":\"new.example.com\",\"type\":\"A\",\"values\":[\"203.0.113.1\"]")).changes()).hasSize(1);
        assertThat(dns.views()).isEmpty();
        assertThat(writes()).isZero();
    }

    @Test
    void survivesOutagesOfCloudflare() {
        cloudflare.fail(503, 503);
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        assertThat(state(id)).as("short outages are bridged").isEqualTo(State.SYNCED);
        cloudflare.fail(400);
        assertThat(dns.sync(id, "admin").status().state()).isEqualTo(State.ERROR);
        assertThat(dns.view(id).status().message()).contains("Simulated failure");
        assertThat(dns.view(id).status().records()).as("what is known stays visible").hasSize(1);
        cloudflare.fail(400, 400);
        dns.sync(id, "admin");
        dns.sync(id, "admin");
        assertThat(context.alerts).containsKey("dns-sync");
        dns.sync(id, "admin");
        assertThat(context.alerts).isEmpty();
        // A deletion that fails is finished later.
        cloudflare.fail(200 + 200);
        assertThatThrownBy(() -> dns.delete(id, false, "admin")).isInstanceOf(AetherException.class);
        assertThat(records()).hasSize(1);
        dns.delete(id, false, "admin");
        assertThat(records()).isEmpty();
    }

    @Test
    void continuesAfterARestart() {
        context.proxies.add(proxy("Proxy-1", "203.0.113.1", 25565));
        create("\"type\":\"A\",\"proxyGroup\":\"Proxy\"");
        api.close();
        start("");
        // Nodes connect one after another when the controller starts, so nothing may be withdrawn at once.
        context.proxies.clear();
        dns.tick();
        assertThat(records()).containsExactly("A play.example.com 203.0.113.1");
        context.proxies.add(proxy("Proxy-1", "203.0.113.1", 25565));
        long before = writes();
        dns.tick();
        assertThat(writes()).isEqualTo(before);
        assertThat(dns.views()).allMatch(v -> v.status().state() == State.SYNCED);
    }

    @Test
    void comparesPublicDnsWithThePolicy() {
        var id = create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        var srv = create("\"type\":\"SRV\",\"values\":[\"play.example.com:25566\"]");
        create("\"name\":\"panel.example.com\",\"type\":\"A\",\"values\":[\"203.0.113.1\"],\"purpose\":\"DASHBOARD\",\"proxied\":true");
        dns.checkHealth();
        assertThat(dns.views()).allMatch(v -> v.status().health().result() == Health.Result.OK);
        assertThat(dns.view(srv).status().health().answers().getFirst().values()).containsExactly("0 0 25566 play.example.com");
        cloudflare.edit(ZONE, cloudflare.rawRecords(ZONE).stream().filter(r -> r.path("name").asString().equals("play.example.com")).findFirst().orElseThrow().path("id").asString(),
            "content", "198.51.100.1");
        dns.checkHealth();
        assertThat(dns.view(id).status().health()).satisfies(h -> {
            assertThat(h.result()).as("the record is new, so resolvers may be behind").isEqualTo(Health.Result.PROPAGATING);
            assertThat(h.message()).contains("198.51.100.1 instead of 203.0.113.1");
        });
    }

    // ---- accounts --------------------------------------------------------------------------------------------------

    @Test
    void keepsTokensSecret() {
        assertThatThrownBy(() -> accounts.add("Second", "wrong-token-that-is-long-enough")).hasMessageContaining("refused the API token");
        assertThatThrownBy(() -> accounts.add("Second", "short")).hasMessageContaining("not a Cloudflare API token");
        assertThatThrownBy(() -> accounts.add("main", FakeCloudflare.TOKEN)).hasMessageContaining("already an account");
        var account = accounts.views().getFirst();
        assertThat(account.zones()).extracting(Zone::name).containsExactlyInAnyOrder("example.com", "example.net");
        assertThat(Json.write(accounts.views())).doesNotContain(FakeCloudflare.TOKEN).doesNotContain("sealed:");
        assertThat(context.stored.get("accounts").toString()).doesNotContain(FakeCloudflare.TOKEN).contains("sealed:");
        assertThat(accounts.change(account.id(), "Renamed", null).name()).isEqualTo("Renamed");
        assertThat(accounts.token(account.id())).isEqualTo(FakeCloudflare.TOKEN);
    }

    @Test
    void readsLongLists() {
        for (int i = 0; i < 250; i++) {
            cloudflare.add(ZONE, "A", "host-" + i + ".example.com", "198.51.100." + i % 250, "");
        }
        assertThat(dns.records(accounts.findZone(ZONE))).hasSize(250);
    }

    @Test
    void refusesTwoPoliciesForOneName() {
        create("\"type\":\"A\",\"values\":[\"203.0.113.1\"]");
        assertThatThrownBy(() -> create("\"type\":\"A\",\"values\":[\"203.0.113.2\"]")).hasMessageContaining("already a policy");
        create("\"type\":\"TXT\",\"values\":[\"one\"]");
        create("\"type\":\"TXT\",\"values\":[\"two\"]");
        assertThat(records()).hasSize(3);
    }
}
