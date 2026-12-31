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
    void pluginsMayOnlyReadUnlessTheGroupSaysOtherwise() {
        assertThat(Json.read("{\"name\":\"A\",\"minecraftVersion\":\"26.3\"}", GroupSpec.class).pluginPermissions()).containsExactly("players.read", "instances.read");
        assertThat(problems("group: {name: A, minecraft-version: '26.3', plugin-permissions: [players.*, groups.write, '*']}")).isEmpty();
        assertThat(problems("group: {name: A, minecraft-version: '26.3', plugin-permissions: [users.write, 'tokens.*', Players]}")).isNotEmpty()
            .allMatch(p -> p.contains("plugin-permissions"));
    }

    @Test
    void aBuilderKeepsEverySetting() throws Exception {
        var spec = GroupBuilder.proxy("Proxy").minecraftVersion("3.4.0").build(7).description("text").instances(1, 9).memory(300, 900).ramLimit(1200)
            .cpuLimit(1.5).diskMb(77).playersPerServer(33).autoScaling(70, 10).fixedCount(3).routingStrategy(RoutingSpec.ROUND_ROBIN).initial(false, 4)
            .fallbackGroups("Lobby").maintenance(true).kickAtMaintenance(false).message("kicked", "bye").tablist(4, new ProxySpec.Page("a", "b"))
            .templates("One").addTemplate("Two").addTemplate("Two").removeTemplate("One").variable("k", "v").property("p", "q").jvmArgs("-Xss1m").persistent(true)
            .backup(new BackupSpec(6, "05:00", 2, List.of("logs"))).roots("eu-1").recovery(new RecoverySpec(RecoverySpec.RootFailurePolicy.WAIT, 1, false, 3, 4)).autoStart(false).priority(5)
            .ports(100, 200).startupTimeoutSeconds(11).stopTimeoutSeconds(12).pluginPermissions("players.*").build();
        var untouched = GroupBuilder.server("Other", "26.3").build();
        for (var field : GroupSpec.class.getRecordComponents()) {
            // Otherwise a setting that the builder forgets would not be noticed below.
            assertThat(field.getAccessor().invoke(spec)).as(field.getName()).isNotEqualTo(field.getAccessor().invoke(untouched));
        }
        assertThat(spec.templates()).containsExactly("Two");
        assertThat(spec.edit().build()).isEqualTo(spec);
        assertThat(spec.edit().variable("k", null).message("kicked", null).build()).satisfies(changed -> {
            assertThat(changed.variables()).isEmpty();
            assertThat(changed.messages()).isEmpty();
        });
    }

    @Test
    void messagesNeedSomethingToShow() {
        var problems = new ArrayList<String>();
        PlayerMessage.chat("<green>Hello").validate(problems::add);
        PlayerMessage.title(null, "Subtitle").validate(problems::add);
        assertThat(problems).isEmpty();
        new PlayerMessage(null, null, null).validate(problems::add);
        PlayerMessage.title(null, null).validate(problems::add);
        PlayerMessage.actionBar("x".repeat(9_000)).validate(problems::add);
        new PlayerMessage(null, null, new PlayerMessage.Title("a", null, -1, null, null)).validate(problems::add);
        assertThat(problems).hasSize(4);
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
