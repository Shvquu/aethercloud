package cloud.aether.protocol;

import cloud.aether.api.GroupAPI;
import cloud.aether.api.PlayerAPI;
import cloud.aether.api.ServerAPI;
import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.GroupBuilder;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.LogLines;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.PlayerSession;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.UpdateInstanceRequest;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The client side of {@link PlayerAPI}, {@link ServerAPI} and {@link GroupAPI}: turns every method into an operation with JSON arguments, which
 * {@code CloudApi} in the controller carries out. Operations are part of the protocol, so within a version they may only be added.
 */
public final class CloudCalls {
    public static final String PLAYERS_LIST = "players.list";
    public static final String PLAYERS_FIND = "players.find";
    public static final String PLAYERS_HISTORY = "players.history";
    public static final String PLAYERS_SEND = "players.send";
    public static final String PLAYERS_KICK = "players.kick";
    public static final String PLAYERS_MESSAGE = "players.message";
    public static final String PLAYERS_BROADCAST = "players.broadcast";
    public static final String SERVERS_LIST = "servers.list";
    public static final String SERVERS_FIND = "servers.find";
    public static final String SERVERS_CREATE = "servers.create";
    public static final String SERVERS_START = "servers.start";
    public static final String SERVERS_STOP = "servers.stop";
    public static final String SERVERS_RESTART = "servers.restart";
    public static final String SERVERS_DELETE = "servers.delete";
    public static final String SERVERS_UPDATE = "servers.update";
    public static final String SERVERS_COMMAND = "servers.command";
    public static final String SERVERS_LOGS = "servers.logs";
    public static final String SERVERS_BACKUPS = "servers.backups";
    public static final String SERVERS_BACKUP = "servers.backup";
    public static final String GROUPS_LIST = "groups.list";
    public static final String GROUPS_FIND = "groups.find";
    public static final String GROUPS_CREATE = "groups.create";
    public static final String GROUPS_PATCH = "groups.patch";
    public static final String GROUPS_DELETE = "groups.delete";
    public static final String GROUPS_MAINTENANCE = "groups.maintenance";
    public static final String GROUPS_SCALE = "groups.scale";

    /** Brings an operation to the controller. The result is null when there is nothing to return. */
    @FunctionalInterface
    public interface Caller {
        CompletableFuture<JsonNode> call(String operation, JsonNode arguments);
    }

    private final Caller caller;
    private final PlayerAPI players = new Players();
    private final ServerAPI servers = new Servers();
    private final GroupAPI groups = new Groups();

    public CloudCalls(Caller caller) {
        this.caller = caller;
    }

    public PlayerAPI players() {
        return players;
    }

    public ServerAPI servers() {
        return servers;
    }

    public GroupAPI groups() {
        return groups;
    }

    /** Names and values in turn. Values that are null are left out. */
    private static ObjectNode arguments(Object... pairs) {
        var arguments = Json.mapper().createObjectNode();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                arguments.set((String) pairs[i], Json.tree(pairs[i + 1]));
            }
        }
        return arguments;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw AetherException.invalid(name + " is required");
        }
        return value;
    }

    private <T> CompletableFuture<T> one(String operation, Class<T> type, Object... arguments) {
        return caller.call(operation, arguments(arguments)).thenApply(value -> value == null || value.isNull() ? null : Json.mapper().treeToValue(value, type));
    }

    private <T> CompletableFuture<Optional<T>> optional(String operation, Class<T> type, Object... arguments) {
        return one(operation, type, arguments).thenApply(Optional::ofNullable);
    }

    private <T> CompletableFuture<List<T>> list(String operation, Class<T> type, Object... arguments) {
        return caller.call(operation, arguments(arguments)).thenApply(value -> value == null ? List.of()
            : value.valueStream().map(entry -> Json.mapper().treeToValue(entry, type)).toList());
    }

    private final class Players implements PlayerAPI {
        @Override
        public CompletableFuture<List<PlayerView>> list() {
            return CloudCalls.this.list(PLAYERS_LIST, PlayerView.class);
        }

        @Override
        public CompletableFuture<List<PlayerView>> onServer(String server) {
            return CloudCalls.this.list(PLAYERS_LIST, PlayerView.class, "server", required(server, "server"));
        }

        @Override
        public CompletableFuture<List<PlayerView>> inGroup(String group) {
            return CloudCalls.this.list(PLAYERS_LIST, PlayerView.class, "group", required(group, "group"));
        }

        @Override
        public CompletableFuture<Optional<PlayerView>> find(String player) {
            return optional(PLAYERS_FIND, PlayerView.class, "player", required(player, "player"));
        }

        @Override
        public CompletableFuture<List<PlayerSession>> history(String player, int limit) {
            return CloudCalls.this.list(PLAYERS_HISTORY, PlayerSession.class, "player", required(player, "player"), "limit", limit);
        }

        @Override
        public CompletableFuture<Void> send(String player, String server) {
            return one(PLAYERS_SEND, Void.class, "player", required(player, "player"), "server", required(server, "server"));
        }

        @Override
        public CompletableFuture<Void> sendToGroup(String player, String group) {
            return one(PLAYERS_SEND, Void.class, "player", required(player, "player"), "group", required(group, "group"));
        }

        @Override
        public CompletableFuture<Void> kick(String player, String reason) {
            return one(PLAYERS_KICK, Void.class, "player", required(player, "player"), "reason", reason);
        }

        @Override
        public CompletableFuture<Void> message(String player, PlayerMessage message) {
            return one(PLAYERS_MESSAGE, Void.class, "player", required(player, "player"), "message", message);
        }

        @Override
        public CompletableFuture<Integer> broadcast(PlayerMessage message) {
            return one(PLAYERS_BROADCAST, Integer.class, "message", message);
        }

        @Override
        public CompletableFuture<Integer> broadcastToServer(String server, PlayerMessage message) {
            return one(PLAYERS_BROADCAST, Integer.class, "server", required(server, "server"), "message", message);
        }

        @Override
        public CompletableFuture<Integer> broadcastToGroup(String group, PlayerMessage message) {
            return one(PLAYERS_BROADCAST, Integer.class, "group", required(group, "group"), "message", message);
        }
    }

    private final class Servers implements ServerAPI {
        private CompletableFuture<InstanceView> change(String operation, String server) {
            return one(operation, InstanceView.class, "server", required(server, "server"));
        }

        @Override
        public CompletableFuture<List<InstanceView>> list() {
            return CloudCalls.this.list(SERVERS_LIST, InstanceView.class);
        }

        @Override
        public CompletableFuture<List<InstanceView>> inGroup(String group) {
            return CloudCalls.this.list(SERVERS_LIST, InstanceView.class, "group", required(group, "group"));
        }

        @Override
        public CompletableFuture<Optional<InstanceView>> find(String server) {
            return optional(SERVERS_FIND, InstanceView.class, "server", required(server, "server"));
        }

        @Override
        public CompletableFuture<List<InstanceView>> create(CreateInstanceRequest request) {
            return CloudCalls.this.list(SERVERS_CREATE, InstanceView.class, "request", request);
        }

        @Override
        public CompletableFuture<InstanceView> start(String server) {
            return change(SERVERS_START, server);
        }

        @Override
        public CompletableFuture<InstanceView> stop(String server, boolean force) {
            return one(SERVERS_STOP, InstanceView.class, "server", required(server, "server"), "force", force);
        }

        @Override
        public CompletableFuture<InstanceView> restart(String server) {
            return change(SERVERS_RESTART, server);
        }

        @Override
        public CompletableFuture<InstanceView> delete(String server) {
            return change(SERVERS_DELETE, server);
        }

        @Override
        public CompletableFuture<InstanceView> update(String server, UpdateInstanceRequest request) {
            return one(SERVERS_UPDATE, InstanceView.class, "server", required(server, "server"), "request", request);
        }

        @Override
        public CompletableFuture<Void> command(String server, String line) {
            return one(SERVERS_COMMAND, Void.class, "server", required(server, "server"), "command", line);
        }

        @Override
        public CompletableFuture<LogLines> logs(String server, int lines) {
            return one(SERVERS_LOGS, LogLines.class, "server", required(server, "server"), "lines", lines);
        }

        @Override
        public CompletableFuture<List<BackupView>> backups(String server) {
            return CloudCalls.this.list(SERVERS_BACKUPS, BackupView.class, "server", required(server, "server"));
        }

        @Override
        public CompletableFuture<BackupView> backup(String server, String note) {
            return one(SERVERS_BACKUP, BackupView.class, "server", required(server, "server"), "note", note);
        }
    }

    private final class Groups implements GroupAPI {
        @Override
        public CompletableFuture<List<GroupSpec>> list() {
            return CloudCalls.this.list(GROUPS_LIST, GroupSpec.class);
        }

        @Override
        public CompletableFuture<Optional<GroupSpec>> find(String group) {
            return optional(GROUPS_FIND, GroupSpec.class, "group", required(group, "group"));
        }

        @Override
        public CompletableFuture<GroupSpec> create(GroupSpec spec) {
            return one(GROUPS_CREATE, GroupSpec.class, "spec", spec);
        }

        @Override
        public CompletableFuture<GroupSpec> edit(String group, Consumer<GroupBuilder> change, boolean setFilesAside) {
            return find(group).thenCompose(found -> {
                var before = found.orElseThrow(() -> AetherException.notFound("Group", group));
                var builder = before.edit();
                change.accept(builder);
                var patch = Json.diff(before, builder.build());
                // An empty patch still asks for the permission, so a missing one is noticed at once.
                return one(GROUPS_PATCH, GroupSpec.class, "group", before.name(), "patch", patch, "setFilesAside", setFilesAside);
            });
        }

        @Override
        public CompletableFuture<Void> delete(String group, boolean force) {
            return one(GROUPS_DELETE, Void.class, "group", required(group, "group"), "force", force);
        }

        @Override
        public CompletableFuture<GroupSpec> setMaintenance(String group, boolean maintenance) {
            return one(GROUPS_MAINTENANCE, GroupSpec.class, "group", required(group, "group"), "enabled", maintenance);
        }

        @Override
        public CompletableFuture<GroupSpec> setServerCount(String group, Integer count) {
            return one(GROUPS_SCALE, GroupSpec.class, "group", required(group, "group"), "count", count);
        }
    }
}
