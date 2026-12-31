package cloud.aether.api;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.LogLines;
import cloud.aether.api.model.UpdateInstanceRequest;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The servers and proxies of the network, also those that do not run. Reading needs {@code instances.read}, changes
 * {@code instances.write}; some methods name another permission.
 *
 * <p>Starting, stopping and deleting is accepted at once and happens afterwards: the returned view has the state of that moment.
 */
public interface ServerAPI {
    /** All servers and proxies. */
    CompletableFuture<List<InstanceView>> list();

    CompletableFuture<List<InstanceView>> inGroup(String group);

    CompletableFuture<Optional<InstanceView>> find(String server);

    /** Creates and starts one more server of a group, on the best root. */
    default CompletableFuture<InstanceView> create(String group) {
        return create(new CreateInstanceRequest(group, null, 1, true)).thenApply(List::getFirst);
    }

    /** Creates servers or proxies of a group, on a root of your choice if the request names one. */
    CompletableFuture<List<InstanceView>> create(CreateInstanceRequest request);

    CompletableFuture<InstanceView> start(String server);

    default CompletableFuture<InstanceView> stop(String server) {
        return stop(server, false);
    }

    /** @param force ends the process without waiting for it to save */
    CompletableFuture<InstanceView> stop(String server, boolean force);

    CompletableFuture<InstanceView> restart(String server);

    /** Stops a server and removes its files, also those of a persistent one. */
    CompletableFuture<InstanceView> delete(String server);

    /** Lets only players with permission join. */
    default CompletableFuture<InstanceView> setMaintenance(String server, boolean maintenance) {
        return update(server, new UpdateInstanceRequest(null, null, null, maintenance));
    }

    /** Changes maintenance, and the resources of a persistent server from its next start. Values that are null stay. */
    CompletableFuture<InstanceView> update(String server, UpdateInstanceRequest request);

    /** Runs a line in the console. Needs {@code instances.console}. */
    CompletableFuture<Void> command(String server, String line);

    /** The last lines of the console, at most 5,000. Needs {@code instances.console}. */
    CompletableFuture<LogLines> logs(String server, int lines);

    /** Backups of a persistent server, newest first. */
    CompletableFuture<List<BackupView>> backups(String server);

    /** Starts a backup of a persistent server, which may run. Needs {@code instances.backups}. */
    CompletableFuture<BackupView> backup(String server, String note);
}
