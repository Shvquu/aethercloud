package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;
import cloud.aether.common.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecordPolicyTest {
    private static final Settings SETTINGS = Json.read("{}", Settings.class);

    private static RecordPolicy policy(String fields) {
        return Json.read("{\"account\":\"a\",\"zoneId\":\"z\",\"zone\":\"example.com\",\"name\":\"play.example.com\"," + fields + "}", RecordPolicy.class).validated(SETTINGS);
    }

    @Test
    void fillsInSensibleValues() {
        var dynamic = policy("\"type\":\"SRV\",\"proxyGroup\":\"Proxy\"");
        assertThat(dynamic.recordName()).isEqualTo("_minecraft._tcp.play.example.com");
        assertThat(dynamic.ttl()).isEqualTo(60);
        assertThat(dynamic.whenEmpty()).isEqualTo(RecordPolicy.WhenEmpty.KEEP);
        assertThat(policy("\"type\":\"AAAA\",\"values\":[\"2001:DB8:0::1\"]").values()).containsExactly("2001:db8::1");
        assertThat(policy("\"type\":\"SRV\",\"values\":[\"Host.Example.com:25566\"]").values()).containsExactly("host.example.com:25566");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "`\"type\":\"A\",\"values\":[\"10.0.0.5\"]`|`private address`",
        "`\"type\":\"A\",\"values\":[\"2001:db8::1\"]`|`not an IPv4 address`",
        "`\"type\":\"A\",\"values\":[\"203.0.113.1\"],\"proxied\":true`|`only carries HTTP`",
        "`\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"proxied\":true,\"purpose\":\"API\"`|`only carries HTTP`",
        "`\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"values\":[\"203.0.113.1\"]`|`not both`",
        "`\"type\":\"A\"`|`at least one value`",
        "`\"type\":\"CNAME\",\"values\":[\"a.example.net\",\"b.example.net\"]`|`exactly one`",
        "`\"type\":\"CNAME\",\"values\":[\"play.example.com\"]`|`itself`",
        "`\"type\":\"CNAME\",\"proxyGroup\":\"Proxy\"`|`can't follow`",
        "`\"type\":\"TXT\",\"values\":[\"x\"],\"proxied\":true`|`can't use Cloudflare's proxy`",
        "`\"type\":\"SRV\",\"values\":[\"203.0.113.1:25565\"]`|`points to a host name`",
        "`\"type\":\"SRV\",\"values\":[\"host.example.com\"]`|`host:port`",
        "`\"type\":\"SRV\",\"values\":[\"host.example.com:25565\"],\"service\":\"minecraft\"`|`_minecraft._tcp`",
        "`\"type\":\"A\",\"values\":[\"203.0.113.1\"],\"ttl\":5`|`TTL`",
        "`\"type\":\"A\",\"values\":[\"203.0.113.1\"],\"name\":\"play.example.org\"`|`not part of the zone`",
        "`\"type\":\"A\",\"values\":[\"203.0.113.1\"],\"name\":\"evilexample.com\"`|`not part of the zone`",
        "`\"type\":\"A\",\"proxyGroup\":\"Proxy\",\"whenEmpty\":\"FALLBACK\"`|`fallback`",
        "`\"values\":[\"203.0.113.1\"]`|`record type`"})
    void explainsWhatIsWrong(String fields, String message) {
        assertThatThrownBy(() -> policy(fields)).isInstanceOf(AetherException.class).hasMessageContaining(message);
    }

    @Test
    void refusesInsecureSettings() {
        assertThatThrownBy(() -> new Settings(null, null, null, null, null, null, "http://api.example.com", null)).hasMessageContaining("https");
        assertThatThrownBy(() -> new Settings(null, 5, null, null, null, null, null, null)).hasMessageContaining("between 30");
        assertThat(new Settings(null, null, 0, null, null, null, "http://127.0.0.1:80/x/", null).apiUrl()).isEqualTo("http://127.0.0.1:80/x");
    }
}
