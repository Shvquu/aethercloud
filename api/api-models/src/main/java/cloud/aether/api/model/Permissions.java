package cloud.aether.api.model;

import java.util.Collection;
import java.util.List;

/** Permission names. A trailing {@code *} grants everything below it. */
public final class Permissions {
    public static final String ALL = "*";
    public static final String SYSTEM_READ = "system.read";
    public static final String SYSTEM_WRITE = "system.write";
    public static final String ROOTS_READ = "roots.read";
    public static final String ROOTS_WRITE = "roots.write";
    public static final String GROUPS_READ = "groups.read";
    public static final String GROUPS_WRITE = "groups.write";
    public static final String INSTANCES_READ = "instances.read";
    /** Create, start, stop, restart and delete instances. */
    public static final String INSTANCES_WRITE = "instances.write";
    /** Read logs and send console commands. */
    public static final String INSTANCES_CONSOLE = "instances.console";
    /** Read and edit files of instances. */
    public static final String INSTANCES_FILES = "instances.files";
    /** Make, restore and delete backups. Restoring replaces the files of an instance. */
    public static final String INSTANCES_BACKUPS = "instances.backups";
    public static final String TEMPLATES_READ = "templates.read";
    public static final String TEMPLATES_WRITE = "templates.write";
    public static final String PLAYERS_READ = "players.read";
    public static final String PLAYERS_WRITE = "players.write";
    public static final String MONITORING_READ = "monitoring.read";
    public static final String MODULES_READ = "modules.read";
    public static final String MODULES_WRITE = "modules.write";
    public static final String USERS_READ = "users.read";
    public static final String USERS_WRITE = "users.write";
    public static final String TOKENS_WRITE = "tokens.write";
    public static final String AUDIT_READ = "audit.read";

    /** Every concrete permission of the core. Modules contribute more. */
    public static final List<String> CORE = List.of(SYSTEM_READ, SYSTEM_WRITE, ROOTS_READ, ROOTS_WRITE, GROUPS_READ, GROUPS_WRITE,
        INSTANCES_READ, INSTANCES_WRITE, INSTANCES_CONSOLE, INSTANCES_FILES, INSTANCES_BACKUPS, TEMPLATES_READ, TEMPLATES_WRITE,
        PLAYERS_READ, PLAYERS_WRITE, MONITORING_READ, MODULES_READ, MODULES_WRITE, USERS_READ, USERS_WRITE, TOKENS_WRITE, AUDIT_READ);

    /** What the plugins of a group can be allowed to do, see {@link GroupSpec#pluginPermissions()}. */
    public static final List<String> PLUGIN = List.of(PLAYERS_READ, PLAYERS_WRITE, INSTANCES_READ, INSTANCES_WRITE, INSTANCES_CONSOLE, INSTANCES_BACKUPS,
        GROUPS_READ, GROUPS_WRITE);
    /** What they may do unless the group says otherwise. Definitions of groups are not included, because their variables can contain passwords. */
    public static final List<String> PLUGIN_DEFAULT = List.of(PLAYERS_READ, INSTANCES_READ);

    private Permissions() {
    }

    public static boolean isValid(String permission) {
        return permission != null && permission.matches("\\*|[a-z0-9-]+(\\.[a-z0-9-]+)*(\\.\\*)?");
    }

    /** Whether a group can give {@code permission} to its plugins: one of {@link #PLUGIN}, or a wildcard that covers at least one of them. */
    public static boolean isForPlugins(String permission) {
        return isValid(permission) && PLUGIN.stream().anyMatch(p -> grants(List.of(permission), p));
    }

    /** Whether {@code granted} covers {@code required}, which may itself be a wildcard. */
    public static boolean grants(Collection<String> granted, String required) {
        for (var candidate : granted) {
            if (candidate.equals(ALL) || candidate.equals(required)
                || candidate.endsWith(".*") && required.startsWith(candidate.substring(0, candidate.length() - 1))) {
                return true;
            }
        }
        return false;
    }
}
