package cloud.aether.api.model;

import java.util.List;

/** Outcome of rolling a template out to the instances that use it. */
public record DeployResult(String template, List<String> restarted, List<String> failed) {
}
