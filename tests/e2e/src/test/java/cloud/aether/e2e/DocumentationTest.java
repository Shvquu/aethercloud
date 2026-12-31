package cloud.aether.e2e;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.NetworkSettings;
import cloud.aether.controller.api.ControllerConfig;
import cloud.aether.node.agent.NodeConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The documentation names every setting, and its links lead somewhere. */
class DocumentationTest {
    private static final Path ROOT = Path.of("../..").toAbsolutePath().normalize();
    private static final Pattern LINK = Pattern.compile("(?<!`)\\[[^\\]]*]\\(([^)\\s]+)\\)");
    private static final Pattern HEADING = Pattern.compile("(?m)^#{1,6} (.+)$");

    @Test
    void everySettingIsDocumented() throws IOException {
        var text = Files.readString(ROOT.resolve("documentation/CONFIGURATION.md"));
        for (var type : List.of(ControllerConfig.class, NodeConfig.class, GroupSpec.class)) {
            var settings = new ArrayList<String>();
            collect(type, "", settings);
            assertThat(settings).as(type.getSimpleName()).isNotEmpty().allSatisfy(name -> assertThat(text).contains("`" + name + "`"));
        }
        for (var component : NetworkSettings.class.getRecordComponents()) {
            assertThat(text).contains("| `" + component.getName() + "` |");
        }
    }

    private static void collect(Class<?> type, String prefix, List<String> names) {
        for (RecordComponent component : type.getRecordComponents()) {
            var name = prefix + component.getName().replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
            if (component.getType().isRecord()) {
                collect(component.getType(), name + ".", names);
            } else {
                names.add(name);
            }
        }
    }

    @Test
    void linksLeadSomewhere() throws IOException {
        var broken = new ArrayList<String>();
        for (var file : documents()) {
            var links = LINK.matcher(withoutCode(Files.readString(file)));
            while (links.find()) {
                var link = links.group(1);
                if (link.startsWith("http:") || link.startsWith("https:") || link.startsWith("mailto:")) {
                    continue;
                }
                var parts = link.split("#", 2);
                var target = parts[0].isEmpty() ? file : file.resolveSibling(parts[0]).normalize();
                if (!Files.exists(target) || parts.length == 2 && !anchors(target).contains(parts[1])) {
                    broken.add(ROOT.relativize(file) + ": " + link);
                }
            }
        }
        assertThat(broken).isEmpty();
    }

    private static List<Path> documents() throws IOException {
        try (var guides = Files.walk(ROOT.resolve("documentation")); var root = Files.list(ROOT)) {
            var documents = Stream.concat(guides, root).filter(f -> f.toString().endsWith(".md")).toList();
            assertThat(documents).hasSizeGreaterThan(20);
            return documents;
        }
    }

    /** The anchors GitHub gives to headings. */
    private static HashSet<String> anchors(Path file) throws IOException {
        var anchors = new HashSet<String>();
        var headings = HEADING.matcher(withoutCode(Files.readString(file)));
        while (headings.find()) {
            anchors.add(headings.group(1).strip().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} _-]", "").replace(' ', '-'));
        }
        return anchors;
    }

    private static String withoutCode(String markdown) {
        return markdown.replaceAll("(?ms)^ *```.*?^ *```", "");
    }
}
