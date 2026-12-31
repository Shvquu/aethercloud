package cloud.aether.api.model;

import java.util.List;

/** A named set of permissions. Built-in roles cannot be changed. */
public record RoleView(String name, String description, List<String> permissions, boolean builtin) {
}
