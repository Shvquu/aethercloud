package cloud.aether.api.model;

import cloud.aether.common.config.ConfigLoader;
import cloud.aether.common.util.Json;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GroupSpecTest {
    private static List<String> problems(String yaml) {
        var spec = new ConfigLoader("NONE", Map.of()).parse(yaml, Holder.class, "test").group();
        var problems = new ArrayList<String>();
        spec.validate(problems::add);
        return problems;
    }

    record Holder(GroupSpec group) {
    }

    @Test
    void acceptsTheDocumentedExample() {
        assertThat(problems("""
            group:
              name: Lobby
              type: PAPER
              minecraft-version: "1.21.11"
              min-servers: 2
              max-servers: 10
              memory: {min: 1024, max: 4096}
              resources: {cpu-limit: 2, ram-limit: 4096}
              scaling: {enabled: true, min-players: 20, max-players: 100, scale-up-threshold: 80, scale-down-threshold: 20}
              templates: [Lobby-Base, Lobby-Maps]
              auto-start: true
            """)).isEmpty();
    }

    @Test
    void rejectsUnsupportedVersionsAndDangerousJvmArguments() {
        assertThat(problems("group: {name: A, minecraft-version: '1.20.4', max-servers: 1}")).anyMatch(p -> p.contains("not supported"));
        assertThat(problems("group: {name: A, minecraft-version: '26.3', max-servers: 1, jvm-args: ['-javaagent:x.jar', '@args', '-XX:OnError=sh', '-XX:+UseZGC']}"))
            .hasSize(3).allMatch(p -> p.contains("jvm-args"));
        assertThat(problems("group: {name: '../x', minecraft-version: '26.3', min-servers: 3, max-servers: 2}")).hasSize(2);
    }

    @Test
    void backupsAreOffUnlessPersistentGroupsAskForThem() {
        assertThat(Json.read("{\"name\":\"A\",\"minecraftVersion\":\"26.3\"}", GroupSpec.class).backup()).isEqualTo(new BackupSpec(0, "04:00", 7, BackupSpec.REGENERATED));
        assertThat(problems("group: {name: A, minecraft-version: '26.3', persistent: true, backup: {interval-hours: 24, time: '23:30', keep: 3, exclude: []}}")).isEmpty();
        assertThat(problems("group: {name: A, minecraft-version: '26.3', backup: {interval-hours: 24}}")).singleElement().asString().contains("only persistent groups");
        assertThat(problems("group: {name: A, minecraft-version: '26.3', persistent: true, backup: {interval-hours: -1, time: '24:00', keep: 0, exclude: ['[']}}")).hasSize(4);
    }

    @Test
    void proxyGroupsSetWhatPlayersSee() {
        assertThat(problems("""
            group:
              name: Proxy
              type: VELOCITY
              kick-at-maintenance: false
              messages: {maintenance: "<red>Back at eight", server-maintenance: "<server> is closed"}
              proxy:
                tablist:
                  interval-seconds: 3
                  pages: [{header: "<aqua>Network", footer: "<online> players"}, {header: "Second page"}]
                motd: [{first-line: "Hello", second-line: "World", hover: ["One", "Two"]}]
                maintenance-motd: [{first-line: "Maintenance", version: "<red>Closed"}]
            """)).isEmpty();
        assertThat(problems("group: {name: P, type: VELOCITY, messages: {hello: x}, proxy: {tablist: {interval-seconds: 0}, motd: [{first-line: '§cRed'}]}}")).hasSize(3);
        assertThat(problems("group: {name: A, minecraft-version: '26.3', messages: {maintenance: x, moved: x, kicked: x}}")).isEmpty();
        assertThat(problems("group: {name: A, minecraft-version: '26.3', messages: {no-server: x}, proxy: {}}")).hasSize(2);
        var old = Json.read("{\"name\":\"Proxy\",\"type\":\"VELOCITY\"}", GroupSpec.class);
        assertThat(old.kickAtMaintenance()).isTrue();
        assertThat(old.proxy()).isEqualTo(ProxySpec.defaults());
        assertThat(Json.read("{\"name\":\"A\",\"minecraftVersion\":\"26.3\"}", GroupSpec.class).proxy()).isNull();
    }

    @Test
    void survivesAJsonRoundTrip() {
        var spec = Json.read("{\"name\":\"Proxy\",\"type\":\"VELOCITY\",\"minServers\":1}", GroupSpec.class);
        assertThat(spec.kind()).isEqualTo(InstanceKind.PROXY);
        assertThat(Json.read(Json.write(spec), GroupSpec.class)).isEqualTo(spec);
    }

    @Test
    void wildcardPermissionsCoverTheirSubtreeOnly() {
        assertThat(Permissions.grants(List.of("instances.*"), "instances.read")).isTrue();
        assertThat(Permissions.grants(List.of("instances.*"), "instancesx.read")).isFalse();
        assertThat(Permissions.grants(List.of("instances.read"), "instances.*")).isFalse();
        assertThat(Permissions.grants(List.of("*"), "anything")).isTrue();
    }
}
