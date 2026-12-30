package cloud.aether.common;

import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.minecraft.Compatibility;
import cloud.aether.common.minecraft.MinecraftVersion;
import cloud.aether.common.minecraft.SoftwareType;
import cloud.aether.common.util.Ids;
import cloud.aether.common.util.SafePaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommonTest {
    @Test
    void secretsAreBoundToTheirContext(@TempDir Path dir) throws Exception {
        var box = SecretBox.loadOrCreate(dir.resolve("key"));
        var sealed = box.encrypt("cloudflare/token", "abc");
        assertThat(sealed).doesNotContain("abc");
        assertThat(SecretBox.loadOrCreate(dir.resolve("key")).decrypt("cloudflare/token", sealed)).isEqualTo("abc");
        assertThatThrownBy(() -> box.decrypt("other", sealed)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void idsAreUniqueAndNamesAreStrict() {
        var ids = new HashSet<String>();
        for (int i = 0; i < 10_000; i++) {
            ids.add(Ids.next("srv"));
        }
        assertThat(ids).hasSize(10_000).allMatch(id -> id.matches("srv_[0-9a-z]{26}"));
        assertThat(Ids.isValidName("Lobby-1")).isTrue();
        assertThat(Ids.isValidName("../etc")).isFalse();
        assertThat(Ids.isValidName("a b")).isFalse();
        assertThat(Ids.isValidName("-rf")).isFalse();
    }

    @Test
    void everySupportedReleaseHasAJavaRequirement() {
        for (var release : Compatibility.RELEASES) {
            int expected = release.startsWith("1.21") ? 21 : 25;
            assertThat(Compatibility.requiredJava(SoftwareType.PAPER, release)).as(release).isEqualTo(expected);
        }
        assertThat(Compatibility.familyOf(MinecraftVersion.parse("1.20.6"))).isEmpty();
        assertThat(Compatibility.familyOf(MinecraftVersion.parse("26.4"))).isEmpty();
        assertThat(MinecraftVersion.parse("1.21.10")).isGreaterThan(MinecraftVersion.parse("1.21.9"));
        assertThat(MinecraftVersion.parse("26.1").atLeast(MinecraftVersion.parse("1.21.11"))).isTrue();
    }

    @Test
    void pathsCannotLeaveTheirRoot(@TempDir Path dir) throws Exception {
        var root = Files.createDirectory(dir.resolve("root"));
        assertThat(SafePaths.resolve(root, "plugins/a.yml")).isEqualTo(root.resolve("plugins/a.yml"));
        assertThatThrownBy(() -> SafePaths.resolve(root, "../x")).isInstanceOf(AetherException.class);
        assertThatThrownBy(() -> SafePaths.resolve(root, "/etc/passwd")).isInstanceOf(AetherException.class);
        Files.createSymbolicLink(root.resolve("link"), dir);
        assertThatThrownBy(() -> SafePaths.resolve(root, "link/secret")).isInstanceOf(AetherException.class);
    }
}
