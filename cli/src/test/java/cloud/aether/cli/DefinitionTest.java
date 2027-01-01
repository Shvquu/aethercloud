package cloud.aether.cli;

import cloud.aether.api.model.GroupSpec;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DefinitionTest {
    private static final String KEBAB = """
        name: Proxy
        type: VELOCITY
        min-servers: 2
        proxy:
          tablist:
            interval-seconds: 7
            pages:
              - header: "Header"
          motd:
            - first-line: "One"
              second-line: "Two"
          maintenance-motd:
            - first-line: "Back at eight"
        messages:
          server-started: "<server> is up"
          moved: "Moved"
        variables:
          forced-host.survival.example.com: Survival
        """;

    @Test
    void readsKebabCaseAlsoInsideOfLists() {
        var group = Main.definition(KEBAB, GroupSpec.class);

        assertThat(group.minServers()).isEqualTo(2);
        assertThat(group.proxy().tablist().intervalSeconds()).isEqualTo(7);
        assertThat(group.proxy().motd().getFirst().firstLine()).isEqualTo("One");
        assertThat(group.proxy().motd().getFirst().secondLine()).isEqualTo("Two");
        assertThat(group.proxy().maintenanceMotd().getFirst().firstLine()).isEqualTo("Back at eight");
    }

    @Test
    void readsCamelCaseInTheSameWay() {
        var camel = KEBAB.replace("min-servers", "minServers").replace("interval-seconds", "intervalSeconds").replace("maintenance-motd", "maintenanceMotd")
            .replace("first-line", "firstLine").replace("second-line", "secondLine");

        assertThat(Main.definition(camel, GroupSpec.class)).isEqualTo(Main.definition(KEBAB, GroupSpec.class));
    }

    @Test
    void keepsNamesOfMessagesAndVariables() {
        var group = Main.definition(KEBAB, GroupSpec.class);

        assertThat(group.messages()).isEqualTo(Map.of("server-started", "<server> is up", "moved", "Moved"));
        assertThat(group.variables()).containsOnlyKeys("forced-host.survival.example.com");
    }
}
