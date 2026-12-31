package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AddressesTest {
    @ParameterizedTest
    @CsvSource({"2001:DB8:0:0:0:0:0:1, 2001:db8::1", "2001:db8:0:1:0:0:0:1, 2001:db8:0:1::1", "0:0:0:0:0:0:0:0, ::", "2001:db8:1:2:3:4:5:6, 2001:db8:1:2:3:4:5:6",
        "2001:db8:0:1:1:1:1:1, 2001:db8:0:1:1:1:1:1", "fe80:0:0:0:1:0:0:0, fe80::1:0:0:0", "203.0.113.7, 203.0.113.7"})
    void writesAddressesInOneNotation(String input, String canonical) {
        assertThat(Addresses.canonical(Addresses.parse(input))).isEqualTo(canonical);
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "172.16.5.5", "192.168.1.1", "127.0.0.1", "169.254.1.1", "100.64.0.1", "0.0.0.0", "198.18.0.1", "224.0.0.1", "255.255.255.255", "::1", "fd00::1", "fe80::1"})
    void recognizesAddressesTheInternetCannotReach(String address) {
        assertThat(Addresses.isPrivate(Addresses.parse(address))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"203.0.113.7", "8.8.8.8", "100.128.0.1", "172.32.0.1", "2001:db8::1", "198.20.0.1"})
    void recognizesPublicAddresses(String address) {
        assertThat(Addresses.isPrivate(Addresses.parse(address))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.2.3", "1.2.3.4.5", "256.1.1.1", "example.com", "1.2.3.4.", "", "localhost"})
    void neverResolvesNames(String text) {
        assertThat(Addresses.parse(text)).isNull();
    }

    @Test
    void normalizesHostNames() {
        assertThat(Addresses.hostname("Name", "Play.Example.COM.")).isEqualTo("play.example.com");
        assertThat(Addresses.hostname("Name", "spiel.bücher.example")).isEqualTo("spiel.xn--bcher-kva.example");
        assertThat(Addresses.hostname("Name", "*.example.com")).isEqualTo("*.example.com");
        for (var invalid : new String[] {"example", "a..b", "-a.example.com", "a b.example.com", "1.2.3.4", null, "a.*.example.com"}) {
            assertThatThrownBy(() -> Addresses.hostname("Name", invalid)).isInstanceOf(AetherException.class);
        }
    }
}
