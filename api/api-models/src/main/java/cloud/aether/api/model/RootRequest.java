package cloud.aether.api.model;

import java.util.List;

/** Creates or updates a root. Null fields keep their current value on update. */
public record RootRequest(String name, String description, String publicAddress, String privateAddress, String network, String region,
                          Double latitude, Double longitude, List<String> tags, List<String> groups, Integer priority,
                          RootState state, RootLimits limits) {
}
