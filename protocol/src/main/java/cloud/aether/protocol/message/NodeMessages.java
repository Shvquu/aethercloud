package cloud.aether.protocol.message;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.FileContent;
import cloud.aether.api.model.FileEntry;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceStats;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.ResourceUsage;
import cloud.aether.protocol.Messages.Name;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Messages between an authenticated node and the controller. */
public final class NodeMessages {
    private NodeMessages() {
    }

    // ---- node to controller -------------------------------------------------------------------------------------

    @Name("node.heartbeat")
    public record Heartbeat(ResourceUsage usage, List<InstanceStats> instances) {
    }

    /** Current state of an instance, used in snapshots. */
    public record InstanceReport(String instanceId, InstanceState state, int port, Instant startedAt) {
    }

    /**
     * Reliable event: an instance changed state.
     *
     * @param message explanation for operators, for example why a start failed
     * @param logTail last console lines when the state is CRASHED
     */
    @Name("instance.state")
    public record InstanceStateChanged(String instanceId, InstanceState state, Integer exitCode, String message, List<String> logTail, Instant at) {
    }

    /** Console output of an instance somebody is watching. */
    @Name("instance.output")
    public record InstanceOutput(String instanceId, List<String> lines) {
    }

    /** Reliable event: a player joined, left or moved. {@code instanceId} is the reporting proxy or server. */
    @Name("player.event")
    public record PlayerEvent(String instanceId, Action action, UUID uuid, String name, String server, Instant at) {
        public enum Action {
            JOIN,
            QUIT,
            /** A proxy moved the player to {@code server}. */
            SWITCH
        }
    }

    /** All players an instance currently has; repairs missed events after a reconnect. */
    @Name("player.snapshot")
    public record PlayerSnapshot(String instanceId, List<Player> players) {
        public record Player(UUID uuid, String name, String server) {
        }
    }

    @Name("template.fetch")
    public record TemplateFetch(String template, int version, long offset) {
    }

    /**
     * @param data base64 of at most {@link cloud.aether.protocol.Protocol#CHUNK_SIZE} bytes
     */
    @Name("template.chunk")
    public record TemplateChunk(String data, boolean last) {
    }

    /** A plugin message for other instances, relayed by the controller. */
    @Name("cloud.message")
    public record CloudMessage(String sourceInstance, String channel, String targetGroup, String targetInstance, JsonNode payload) {
    }

    /**
     * What a node knows about a finished backup. The same is stored next to the archive, so that the list of backups can be rebuilt from the files.
     *
     * @param node      name of the root that made it
     * @param size      bytes of the archive
     * @param data      bytes of the files in it
     * @param sha256    digest of the archive
     * @param exclude   patterns of files that were left out
     */
    public record BackupFile(String id, String instanceId, String name, InstanceKind kind, String group, String version, String node,
                             BackupView.Reason reason, String note,
                             List<String> exclude, Instant createdAt, Instant finishedAt, long size, long data, int files, String sha256, List<String> warnings) {
    }

    /**
     * Reliable event: a backup is finished.
     *
     * @param file  null if it failed
     * @param error why it failed; null without a file if the instance has no files yet
     */
    @Name("backup.finished")
    public record BackupFinished(String backupId, BackupFile file, String error) {
    }

    /** Reliable event: the files of a backup are in place, or {@code error} tells why not. The files from before are untouched after an error. */
    @Name("backup.restored")
    public record BackupRestored(String backupId, String instanceId, String error) {
    }

    // ---- controller to node -------------------------------------------------------------------------------------

    /** Everything a node needs to provision and start an instance. */
    @Name("instance.start")
    public record StartInstance(String instanceId, String name, String group, cloud.aether.common.minecraft.SoftwareType software, String version,
                                Integer build, int port, String bindAddress, int memoryMinMb, int memoryMaxMb, double cpuLimit, int maxPlayers,
                                boolean persistent, boolean maintenance, List<TemplateLayer> templates, List<String> jvmArgs,
                                Map<String, String> properties, Map<String, String> variables, String forwardingSecret, boolean eulaAccepted,
                                int startupTimeoutSeconds, int stopTimeoutSeconds) {
        /** The same instance, whose directory stays when it ends. */
        public StartInstance keepingFiles() {
            return new StartInstance(instanceId, name, group, software, version, build, port, bindAddress, memoryMinMb, memoryMaxMb, cpuLimit,
                maxPlayers, true, maintenance, templates, jvmArgs, properties, variables, forwardingSecret, eulaAccepted, startupTimeoutSeconds,
                stopTimeoutSeconds);
        }

        @Override
        public String toString() {
            return "StartInstance[" + name + "]";
        }
    }

    /**
     * One template in the order of application; later layers overwrite earlier ones.
     *
     * @param source download URL for HTTP templates
     */
    public record TemplateLayer(String name, cloud.aether.api.model.TemplateView.TemplateStorage storage, int version, String sha256, String source,
                                List<String> exclusions) {
    }

    /**
     * @param force kill the process instead of asking it to stop
     */
    @Name("instance.stop")
    public record StopInstance(String instanceId, boolean force, String reason) {
    }

    /** Stops the instance if needed and removes its directory. */
    @Name("instance.delete")
    public record DeleteInstance(String instanceId) {
    }

    /** The instance that runs has become persistent: its directory stays when it ends. Agents before 1.1 do not know this request. */
    @Name("instance.keep-files")
    public record KeepFiles(String instanceId) {
    }

    /**
     * The stopped instance is no longer persistent: moves its directory away, so that the next start begins with fresh files and nothing is
     * lost. Does nothing when there is no directory. Agents before 1.1 do not know this request.
     */
    @Name("instance.set-files-aside")
    public record SetFilesAside(String instanceId, String name) {
    }

    @Name("instance.command")
    public record ConsoleCommand(String instanceId, String command) {
    }

    @Name("instance.logs")
    public record FetchLogs(String instanceId, int lines) {
    }

    @Name("instance.watch")
    public record WatchOutput(String instanceId, boolean enabled) {
    }

    @Name("instance.metadata")
    public record InstanceMetadata(String instanceId, boolean maintenance, Map<String, String> attributes) {
    }

    @Name("files.list")
    public record ListFiles(String instanceId, String path) {
    }

    @Name("files.listing")
    public record FileListing(List<FileEntry> entries) {
    }

    @Name("files.read")
    public record ReadFile(String instanceId, String path) {
    }

    @Name("files.write")
    public record WriteFile(String instanceId, FileContent file) {
    }

    /** Makes a backup in the background. The answer means that it was accepted; {@link BackupFinished} follows. */
    @Name("backup.create")
    public record CreateBackup(String backupId, String instanceId, String name, InstanceKind kind, String group, String version,
                               BackupView.Reason reason, String note,
                               List<String> exclude) {
    }

    /**
     * Replaces the files of a stopped instance in the background; {@link BackupRestored} follows.
     *
     * @param sourceInstanceId instance the backup was made of
     * @param before           backup of the current files to make first, or null
     */
    @Name("backup.restore")
    public record RestoreBackup(String backupId, String sourceInstanceId, String instanceId, CreateBackup before) {
    }

    @Name("backup.delete")
    public record DeleteBackup(String backupId, String instanceId) {
    }

    @Name("backup.list")
    public record ListBackups() {
    }

    /** @param active ids of backups that are being made or restored */
    @Name("backup.listing")
    public record BackupListing(List<BackupFile> files, List<String> active) {
    }

    /** Restarts the agent process; managed servers keep running. */
    @Name("node.restart")
    public record RestartAgent() {
    }

    @Name("node.logs")
    public record AgentLogs(int lines) {
    }

    @Name("node.processes")
    public record ListProcesses() {
    }

    @Name("node.process-list")
    public record ProcessList(List<ManagedProcess> processes) {
    }

    /**
     * @param linked whether the AETHER plugin inside the process is connected to the node
     */
    public record ManagedProcess(String instanceId, String name, long pid, InstanceState state, boolean linked, Instant startedAt) {
    }

    /**
     * Sends a player to another server through the proxy they are connected to.
     *
     * @param group when not null, the proxy chooses a server of this group; {@code server} is for proxies that do not know the field
     */
    @Name("player.send")
    public record SendPlayer(String proxyInstanceId, UUID uuid, String server, String group) {
    }

    /** Shows a message to players on a proxy, or on a server they have joined directly. */
    @Name("player.show-message")
    public record ShowMessage(String instanceId, List<UUID> players, PlayerMessage message) {
    }

    /**
     * What a plugin asks of the controller. The node vouches for the instance, and the controller checks its group's permissions.
     *
     * @param operation see {@link cloud.aether.protocol.CloudCalls}
     */
    @Name("cloud.call")
    public record CloudCall(String instanceId, String operation, JsonNode arguments) {
    }

    /** @param value null when there is nothing to return */
    @Name("cloud.result")
    public record CloudResult(JsonNode value) {
    }

    @Name("player.kick")
    public record KickPlayer(String instanceId, UUID uuid, String reason) {
    }
}
