package cloud.aether.api;

import cloud.aether.api.model.GroupBuilder;
import cloud.aether.api.model.GroupSpec;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Server groups and proxy groups with all their settings. Reading needs {@code groups.read}, changes {@code groups.write}.
 *
 * <p>Whoever may change groups decides what runs on the root servers and can also widen the permissions of other groups up to their own, so give
 * {@code groups.write} only to groups whose plugins you trust.
 */
public interface GroupAPI {
    /** All groups; {@link GroupSpec#kind()} tells servers from proxies. */
    CompletableFuture<List<GroupSpec>> list();

    CompletableFuture<Optional<GroupSpec>> find(String group);

    /** Creates a group, see {@link GroupBuilder#server} and {@link GroupBuilder#proxy}. */
    CompletableFuture<GroupSpec> create(GroupSpec spec);

    /**
     * Changes settings of a group:
     *
     * <pre>{@code
     * groups.edit("BedWars", group -> group.instances(4, 20).variable("mode", "duels"));
     * }</pre>
     *
     * Only what {@code change} sets to another value is sent, so settings that others change at the same time stay as they are. Maintenance, routing,
     * numbers of instances and variables apply at once, the rest when an instance starts the next time. {@code change} runs on another thread.
     *
     * @return the group after the change
     */
    default CompletableFuture<GroupSpec> edit(String group, Consumer<GroupBuilder> change) {
        return edit(group, change, false);
    }

    /** @param setFilesAside confirms that the servers of a group that is no longer persistent begin with fresh files at their next start */
    CompletableFuture<GroupSpec> edit(String group, Consumer<GroupBuilder> change, boolean setFilesAside);

    /** @param force also deletes its instances and their files */
    CompletableFuture<Void> delete(String group, boolean force);

    /** Lets only players with permission join. */
    CompletableFuture<GroupSpec> setMaintenance(String group, boolean maintenance);

    /** Fixes the number of instances; null returns to automatic scaling. */
    CompletableFuture<GroupSpec> setServerCount(String group, Integer count);

    /** Sets a variable, which plugins on the servers of the group read as metadata at once; null removes it. */
    default CompletableFuture<GroupSpec> setVariable(String group, String name, String value) {
        return edit(group, builder -> builder.variable(name, value));
    }
}
