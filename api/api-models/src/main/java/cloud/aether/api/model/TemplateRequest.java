package cloud.aether.api.model;

import java.util.List;
import java.util.Map;

public record TemplateRequest(String name, TemplateView.TemplateScope scope, String parent, TemplateView.TemplateStorage storage,
                              String description, List<String> exclusions, Map<String, String> variables) {
}
