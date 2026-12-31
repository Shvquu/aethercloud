package cloud.aether.module;

import java.util.List;

/**
 * Contents of {@code META-INF/aether-module.json}.
 *
 * @param id          stable identifier, part of URLs and storage: lower-case letters, digits and dashes
 * @param main        class that implements {@link AetherModule}
 * @param apiVersion  major version of the module API the module was built for, see {@link #API_VERSION}
 * @param permissions permissions the module's routes use; they always start with {@code modules.<id>.}
 * @param secrets     top-level configuration keys that are stored encrypted and never shown again
 */
public record ModuleDescriptor(String id, String name, String version, String description, String main, int apiVersion, List<String> permissions,
                               List<String> secrets) {
    public static final int API_VERSION = 1;

    public ModuleDescriptor {
        permissions = permissions == null ? List.of() : List.copyOf(permissions);
        secrets = secrets == null ? List.of() : List.copyOf(secrets);
    }
}
