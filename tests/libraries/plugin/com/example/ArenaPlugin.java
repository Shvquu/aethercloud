package com.example;

import cloud.aether.api.model.GroupBuilder;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.bridge.api.AetherAPI;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.proxy.api.AetherProxyAPI;

import java.util.concurrent.CompletableFuture;

/** What a plugin does with PlayerAPI, ServerAPI and GroupAPI. It is compiled with the API for plugins alone. */
final class ArenaPlugin {
    private ArenaPlugin() {
    }

    static CompletableFuture<GroupSpec> open(AetherAPI aether) {
        aether.getPlayerAPI().broadcastToGroup("Lobby", PlayerMessage.title("<gold>Arena", "opens now"));
        aether.getServerAPI().create("Arena");
        return aether.getGroupAPI().edit("Arena", group -> group.instances(2, 8).maintenance(false).message("kicked", "<red>Game over"));
    }

    static CompletableFuture<Boolean> create(AetherProxyAPI aether) {
        return aether.getGroupAPI().create(GroupBuilder.server("Arena", "26.3").instances(1, 4).build()).handle((group, error) ->
            error == null || error.getCause() instanceof AetherException e && e.code() == ErrorCode.CONFLICT);
    }
}
