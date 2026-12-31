package cloud.aether.controller.api;

import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.api.model.PlayerSession;
import cloud.aether.api.model.PlayerView;
import cloud.aether.common.AetherException;
import cloud.aether.controller.core.ControllerCore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** {@code id} accepts a UUID or the name of an online player. */
@RestController
@RequestMapping("/api/v1/players")
class PlayerController {
    /** Either a server, or a group whose routing strategy chooses one. */
    record SendRequest(String server, String group) {
    }

    /** Without server and group, everybody sees the message. */
    record BroadcastRequest(PlayerMessage message, String server, String group) {
    }

    record BroadcastResult(int players) {
    }

    record KickRequest(String reason) {
    }

    private final ControllerCore core;

    PlayerController(ControllerCore core) {
        this.core = core;
    }

    @GetMapping
    @RequirePermission(Permissions.PLAYERS_READ)
    List<PlayerView> list() {
        return List.copyOf(core.players().online());
    }

    @GetMapping("/{id}")
    @RequirePermission(Permissions.PLAYERS_READ)
    PlayerView get(@PathVariable String id) {
        return core.players().require(id);
    }

    @GetMapping("/{id}/history")
    @RequirePermission(Permissions.PLAYERS_READ)
    List<PlayerSession> history(@PathVariable String id, @RequestParam(defaultValue = "50") int limit) {
        return core.players().history(id, Ranges.limit(limit, 500));
    }

    @PostMapping("/{id}/send")
    @RequirePermission(Permissions.PLAYERS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void send(@PathVariable String id, @RequestBody SendRequest request, HttpServletRequest http) {
        if ((request.server() == null) == (request.group() == null)) {
            throw AetherException.invalid("Either server or group is required");
        }
        var player = core.players().require(id);
        if (request.group() != null) {
            Web.audit(http, "group", request.group());
            core.players().sendToGroup(player, core.groups().get(InstanceKind.SERVER, request.group()).name()).join();
        } else {
            Web.audit(http, "server", request.server());
            core.players().send(player, request.server()).join();
        }
    }

    @PostMapping("/{id}/message")
    @RequirePermission(Permissions.PLAYERS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void message(@PathVariable String id, @RequestBody PlayerMessage message) {
        core.players().show(List.of(core.players().require(id)), message).join();
    }

    /** Shows a message to everybody, or to those on a server or in a group. */
    @PostMapping("/broadcast")
    @RequirePermission(Permissions.PLAYERS_WRITE)
    BroadcastResult broadcast(@RequestBody BroadcastRequest request, HttpServletRequest http) {
        if (request.server() != null && request.group() != null) {
            throw AetherException.invalid("Only one of server and group is possible");
        }
        var receivers = core.players().online();
        if (request.server() != null) {
            Web.audit(http, "server", request.server());
            receivers = core.players().on(core.view().requireInstance(null, request.server()));
        } else if (request.group() != null) {
            Web.audit(http, "group", request.group());
            receivers = core.players().inGroup(core.groups().find(request.group()).name());
        }
        return new BroadcastResult(core.players().show(receivers, request.message()).join());
    }

    @PostMapping("/{id}/kick")
    @RequirePermission(Permissions.PLAYERS_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void kick(@PathVariable String id, @RequestBody(required = false) KickRequest request, HttpServletRequest http) {
        var reason = request == null ? null : request.reason();
        Web.audit(http, "reason", String.valueOf(reason));
        core.players().kick(core.players().require(id), reason).join();
    }
}
