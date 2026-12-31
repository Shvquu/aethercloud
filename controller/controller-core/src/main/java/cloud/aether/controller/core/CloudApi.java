package cloud.aether.controller.core;

import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.UpdateInstanceRequest;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.Instance;
import cloud.aether.protocol.CloudCalls;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Carries out the operations of {@link CloudCalls}, the controller's side of PlayerAPI, ServerAPI and GroupAPI. Plugins have the permissions of
 * the group their server belongs to; modules have all. Changes to servers and groups, and kicks, are written to the audit log. Moving players and
 * showing messages is not, because plugins do that all the time.
 */
public final class CloudApi {
    private static final Logger LOG = LoggerFactory.getLogger(CloudApi.class);
    private static final int MAX_HISTORY = 500;

    /** The arguments of one call, and who makes it. */
    private record Call(Collection<String> held, JsonNode arguments) {
        String text(String name) {
            var value = arguments.path(name).asString("");
            return value.isBlank() ? null : value;
        }

        String require(String name) {
            var value = text(name);
            if (value == null) {
                throw AetherException.invalid(name + " is required");
            }
            return value;
        }

        boolean flag(String name) {
            return arguments.path(name).asBoolean(false);
        }

        <T> T object(String name, Class<T> type) {
            if (!(arguments.get(name) instanceof ObjectNode node)) {
                throw AetherException.invalid(name + " is required");
            }
            return Json.mapper().treeToValue(node, type);
        }
    }

    @FunctionalInterface
    private interface Handler {
        Object handle(Call call);
    }

    private record Operation(String permission, boolean audited, Handler handler) {
    }

    private final ControllerCore core;
    private final GroupRepository groups;
    private final Map<String, Operation> operations = new HashMap<>();

    CloudApi(ControllerCore core, GroupRepository groups) {
        this.core = core;
        this.groups = groups;
        players();
        servers();
        groups();
    }

    /** What a plugin on {@code source} asks for. */
    JsonNode call(Instance source, String operation, JsonNode arguments) {
        var held = groups.find(source.group()).map(GroupSpec::pluginPermissions).orElse(List.of());
        return call(source.name(), "plugin", held, source.group(), operation, arguments);
    }

    /** The APIs for a module. Calls run on their own threads, as those of plugins do. */
    public CloudCalls forModule(String id) {
        return new CloudCalls((operation, arguments) -> CompletableFuture.supplyAsync(
            () -> call(id, "module", List.of(Permissions.ALL), null, operation, arguments), core.workers()));
    }

    private JsonNode call(String actor, String actorType, Collection<String> held, String group, String name, JsonNode arguments) {
        var operation = name == null ? null : operations.get(name);
        if (operation == null) {
            throw new AetherException(ErrorCode.UNSUPPORTED, "The controller does not know the operation '" + name + "'; upgrade it");
        }
        boolean success = false;
        try {
            if (!Permissions.grants(held, operation.permission)) {
                throw new AetherException(ErrorCode.FORBIDDEN, "Plugins on servers of group '" + group + "' need the permission '" + operation.permission
                    + "' for this. Add it to plugin-permissions of the group");
            }
            var result = operation.handler.handle(new Call(held, arguments == null ? Json.mapper().createObjectNode() : arguments));
            success = true;
            return result == null ? null : Json.tree(result);
        } catch (JacksonException e) {
            throw AetherException.invalid("Invalid arguments for " + name + ": " + e.getOriginalMessage());
        } finally {
            if (operation.audited) {
                audit(actor, actorType, name, arguments, success);
            }
        }
    }

    private void audit(String actor, String actorType, String operation, JsonNode arguments, boolean success) {
        try {
            var details = new LinkedHashMap<String, Object>();
            String target = "";
            if (arguments != null) {
                for (var name : List.of("player", "server", "group")) {
                    target = target.isEmpty() ? arguments.path(name).asString("") : target;
                }
                if (arguments.path("spec").has("name")) {
                    target = arguments.path("spec").path("name").asString("");
                }
                for (var name : List.of("command", "force", "count", "enabled", "reason", "request", "note")) {
                    if (arguments.has(name)) {
                        details.put(name, arguments.get(name));
                    }
                }
                if (arguments.get("patch") instanceof ObjectNode patch) {
                    // Only the names: values can be secrets.
                    details.put("changed", List.copyOf(patch.propertyNames()));
                }
            }
            core.audit().append(actor, actorType, null, operation, target, success, details);
        } catch (RuntimeException e) {
            LOG.error("Cannot write the audit entry for {} of {}", operation, actor, e);
        }
    }

    // ---- players -------------------------------------------------------------------------------------------------

    private void players() {
        operations.put(CloudCalls.PLAYERS_LIST, new Operation(Permissions.PLAYERS_READ, false, this::receivers));
        operations.put(CloudCalls.PLAYERS_FIND, new Operation(Permissions.PLAYERS_READ, false, c -> core.players().find(c.require("player")).orElse(null)));
        operations.put(CloudCalls.PLAYERS_HISTORY, new Operation(Permissions.PLAYERS_READ, false,
            c -> core.players().history(c.require("player"), Math.clamp(c.arguments.path("limit").asInt(50), 1, MAX_HISTORY))));
        operations.put(CloudCalls.PLAYERS_SEND, new Operation(Permissions.PLAYERS_WRITE, false, c -> {
            var player = core.players().require(c.require("player"));
            return c.text("group") != null ? core.players().sendToGroup(player, group(c.text("group")).name()).join()
                : core.players().send(player, c.require("server")).join();
        }));
        operations.put(CloudCalls.PLAYERS_KICK, new Operation(Permissions.PLAYERS_WRITE, true,
            c -> core.players().kick(core.players().require(c.require("player")), c.text("reason")).join()));
        operations.put(CloudCalls.PLAYERS_MESSAGE, new Operation(Permissions.PLAYERS_WRITE, false, c -> {
            core.players().show(List.of(core.players().require(c.require("player"))), c.object("message", PlayerMessage.class)).join();
            return null;
        }));
        operations.put(CloudCalls.PLAYERS_BROADCAST, new Operation(Permissions.PLAYERS_WRITE, false,
            c -> core.players().show(receivers(c), c.object("message", PlayerMessage.class)).join()));
    }

    /** Everybody, or those on a server or in a group. */
    private List<PlayerView> receivers(Call call) {
        if (call.text("server") != null) {
            return core.players().on(instance(call));
        }
        return call.text("group") != null ? core.players().inGroup(group(call.text("group")).name()) : List.copyOf(core.players().online());
    }

    // ---- servers and proxies -------------------------------------------------------------------------------------

    private void servers() {
        operations.put(CloudCalls.SERVERS_LIST, new Operation(Permissions.INSTANCES_READ, false, c -> {
            var all = new ArrayList<InstanceView>();
            for (var kind : InstanceKind.values()) {
                core.view().instances(kind).stream().filter(i -> c.text("group") == null || i.group().equalsIgnoreCase(c.text("group"))).forEach(all::add);
            }
            return all;
        }));
        operations.put(CloudCalls.SERVERS_FIND, new Operation(Permissions.INSTANCES_READ, false,
            c -> core.instanceRepository().find(c.require("server")).map(core.view()::view).orElse(null)));
        operations.put(CloudCalls.SERVERS_CREATE, new Operation(Permissions.INSTANCES_WRITE, true, c -> {
            var request = c.object("request", CreateInstanceRequest.class);
            if (request.group() == null) {
                throw AetherException.invalid("group is required");
            }
            return core.instances().create(group(request.group()).kind(), request).stream().map(core.view()::view).toList();
        }));
        operations.put(CloudCalls.SERVERS_START, change(c -> core.instances().start(instance(c))));
        operations.put(CloudCalls.SERVERS_STOP, change(c -> core.instances().stop(instance(c), c.flag("force"))));
        operations.put(CloudCalls.SERVERS_RESTART, change(c -> core.instances().restart(instance(c))));
        operations.put(CloudCalls.SERVERS_DELETE, change(c -> core.instances().delete(instance(c))));
        operations.put(CloudCalls.SERVERS_UPDATE, change(c -> core.instances().update(instance(c), c.object("request", UpdateInstanceRequest.class))));
        operations.put(CloudCalls.SERVERS_COMMAND, new Operation(Permissions.INSTANCES_CONSOLE, true,
            c -> core.instances().command(instance(c), c.require("command")).join()));
        operations.put(CloudCalls.SERVERS_LOGS, new Operation(Permissions.INSTANCES_CONSOLE, false,
            c -> core.instances().logs(instance(c), c.arguments.path("lines").asInt(200)).join()));
        operations.put(CloudCalls.SERVERS_BACKUPS, new Operation(Permissions.INSTANCES_READ, false, c -> core.backups().list(instance(c))));
        operations.put(CloudCalls.SERVERS_BACKUP, new Operation(Permissions.INSTANCES_BACKUPS, true, c -> core.backups().create(instance(c), c.text("note"))));
    }

    private interface Change {
        Instance apply(Call call);
    }

    private Operation change(Change change) {
        return new Operation(Permissions.INSTANCES_WRITE, true, c -> core.view().view(change.apply(c)));
    }

    private Instance instance(Call call) {
        return core.view().requireInstance(null, call.require("server"));
    }

    // ---- groups --------------------------------------------------------------------------------------------------

    private void groups() {
        operations.put(CloudCalls.GROUPS_LIST, new Operation(Permissions.GROUPS_READ, false, c -> groups.findAll()));
        operations.put(CloudCalls.GROUPS_FIND, new Operation(Permissions.GROUPS_READ, false, c -> groups.find(c.require("group")).orElse(null)));
        operations.put(CloudCalls.GROUPS_CREATE, new Operation(Permissions.GROUPS_WRITE, true, c -> {
            var spec = c.object("spec", GroupSpec.class);
            GroupService.checkGrants(null, spec, c.held);
            return core.groups().create(spec.kind(), spec);
        }));
        operations.put(CloudCalls.GROUPS_PATCH, new Operation(Permissions.GROUPS_WRITE, true, c -> {
            var group = group(c.require("group"));
            return core.groups().patch(group.kind(), group.name(), c.object("patch", ObjectNode.class), c.held, c.flag("setFilesAside"));
        }));
        operations.put(CloudCalls.GROUPS_DELETE, new Operation(Permissions.GROUPS_WRITE, true, c -> {
            var group = group(c.require("group"));
            core.groups().delete(group.kind(), group.name(), c.flag("force"));
            return null;
        }));
        operations.put(CloudCalls.GROUPS_MAINTENANCE, new Operation(Permissions.GROUPS_WRITE, true, c -> {
            var group = group(c.require("group"));
            return core.groups().setMaintenance(group.kind(), group.name(), c.flag("enabled"));
        }));
        operations.put(CloudCalls.GROUPS_SCALE, new Operation(Permissions.GROUPS_WRITE, true, c -> {
            var group = group(c.require("group"));
            return core.groups().setManualCount(group.kind(), group.name(), c.arguments.hasNonNull("count") ? c.arguments.get("count").asInt() : null);
        }));
    }

    private GroupSpec group(String name) {
        return core.groups().find(name);
    }
}
