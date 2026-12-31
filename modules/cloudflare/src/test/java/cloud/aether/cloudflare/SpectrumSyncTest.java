package cloud.aether.cloudflare;

import cloud.aether.cloudflare.Status.State;
import cloud.aether.common.util.Json;
import cloud.aether.module.testing.TestModuleContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static cloud.aether.module.testing.TestModuleContext.proxy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpectrumSyncTest {
    private final FakeCloudflare cloudflare = new FakeCloudflare("example.com");
    private final CloudflareApi api = new CloudflareApi(cloudflare.apiUrl(), Duration.ofMillis(5));
    private TestModuleContext context;
    private ChangeLog log;

    private SpectrumSync start(boolean dryRun) {
        context = new TestModuleContext("{\"spectrum\":true,\"dryRun\":" + dryRun + ",\"apiUrl\":\"" + cloudflare.apiUrl() + "\"}");
        var accounts = new Accounts(context, api);
        accounts.add("Main", FakeCloudflare.TOKEN);
        log = new ChangeLog(context.documents("changes"), 100);
        return new SpectrumSync(context, context.config(Settings.class), accounts, api, new Prober(), log);
    }

    @AfterEach
    void stop() {
        api.close();
        cloudflare.close();
    }

    private static SpectrumPolicy policy(String fields) {
        return Json.read("{\"zone\":\"example.com\",\"name\":\"play.example.com\"," + fields + "}", SpectrumPolicy.class);
    }

    private List<String> origins() {
        return cloudflare.spectrumApps("example.com").stream().flatMap(a -> a.path("origin_direct").valueStream()).map(o -> o.asString()).toList();
    }

    @Test
    void forwardsToTheProxiesThatWork() {
        var spectrum = start(false);
        context.proxies.addAll(List.of(proxy("Proxy-1", "203.0.113.1", 25565), proxy("Proxy-2", "2001:db8::2", 25570), proxy("Proxy-3", "192.168.0.3", 25565)));
        var view = spectrum.create(policy("\"proxyGroup\":\"Proxy\",\"proxyProtocol\":true"), "admin");
        assertThat(view.state()).isEqualTo(State.SYNCED);
        assertThat(view.notes()).singleElement().asString().contains("Proxy-3").doesNotContain("192.168");
        assertThat(origins()).containsExactly("tcp://203.0.113.1:25565", "tcp://[2001:db8::2]:25570");
        assertThat(cloudflare.spectrumApps("example.com").iterator().next().path("proxy_protocol").asString()).isEqualTo("v2");

        int before = cloudflare.requests.size();
        spectrum.tick();
        assertThat(cloudflare.requests).as("nothing changed").hasSize(before);
        context.proxies.removeFirst();
        spectrum.tick();
        assertThat(origins()).containsExactly("tcp://[2001:db8::2]:25570");
        context.proxies.clear();
        spectrum.tick();
        assertThat(origins()).as("an application can't exist without an origin").hasSize(1);
        assertThat(spectrum.views().getFirst().state()).isEqualTo(State.HOLDING);
        assertThat(context.alerts).containsKey("spectrum");

        spectrum.delete(view.policy().id(), "admin");
        assertThat(cloudflare.spectrumApps("example.com")).isEmpty();
        assertThat(spectrum.views()).isEmpty();
        assertThat(context.alerts).isEmpty();
        assertThat(log.latest(10, null)).extracting(e -> e.action().name()).containsExactly("DELETE", "UPDATE", "CREATE");
    }

    @Test
    void leavesApplicationsOfOthersAlone() {
        var spectrum = start(false);
        api.createSpectrumApp(FakeCloudflare.TOKEN, cloudflare.zoneId("example.com"), java.util.Map.of("dns", java.util.Map.of("name", "play.example.com"), "protocol", "tcp/25565"));
        var view = spectrum.create(policy("\"origins\":[\"203.0.113.1:25565\"]"), "admin");
        assertThat(view.state()).isEqualTo(State.CONFLICT);
        spectrum.delete(view.policy().id(), "admin");
        assertThat(cloudflare.spectrumApps("example.com")).hasSize(1);
        assertThatThrownBy(() -> spectrum.create(policy("\"origins\":[\"10.0.0.1:25565\"]"), "admin")).hasMessageContaining("private address");
    }

    @Test
    void dryRunNeverWrites() {
        var spectrum = start(true);
        var view = spectrum.create(policy("\"origins\":[\"203.0.113.1:25565\"]"), "admin");
        assertThat(view.state()).isEqualTo(State.PENDING);
        assertThat(view.origins()).isEmpty();
        spectrum.delete(view.policy().id(), "admin");
        assertThat(cloudflare.requests).allMatch(r -> r.startsWith("GET"));
    }
}
