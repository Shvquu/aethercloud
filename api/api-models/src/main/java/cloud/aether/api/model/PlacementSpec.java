package cloud.aether.api.model;

import java.util.List;

/**
 * Restricts where a group's instances may run. Empty lists do not restrict.
 *
 * @param roots      only these roots
 * @param rootGroups roots in at least one of these root groups
 * @param regions    roots in one of these regions
 * @param tags       roots that carry all of these tags
 * @param spread     prefer roots that run fewer instances of the same group; for proxies this comes before everything else
 */
public record PlacementSpec(List<String> roots, List<String> excludeRoots, List<String> rootGroups, List<String> regions,
                            List<String> tags, Boolean spread) {
    public PlacementSpec {
        roots = roots == null ? List.of() : List.copyOf(roots);
        excludeRoots = excludeRoots == null ? List.of() : List.copyOf(excludeRoots);
        rootGroups = rootGroups == null ? List.of() : List.copyOf(rootGroups);
        regions = regions == null ? List.of() : List.copyOf(regions);
        tags = tags == null ? List.of() : List.copyOf(tags);
        spread = spread == null || spread;
    }

    public static PlacementSpec anywhere() {
        return new PlacementSpec(null, null, null, null, null, null);
    }
}
