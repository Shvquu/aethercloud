package com.example;

import cloud.aether.api.model.GroupBuilder;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.PlayerMessage;
import cloud.aether.bridge.api.AetherAPI;
import cloud.aether.module.AetherModule;
import cloud.aether.module.ModuleContext;
import cloud.aether.module.testing.TestModuleContext;
import cloud.aether.proxy.api.AetherProxyAPI;
import cloud.aether.sdk.AetherClient;

import java.util.concurrent.CompletableFuture;

/** Uses every library that is meant to be added directly, as a program outside of this repository does. */
public final class Consumer implements AetherModule {
    record Config(String greeting) {
    }

    private String greeting;

    /** Everything a plugin needs for PlayerAPI, ServerAPI and GroupAPI comes with the bridge or proxy API. */
    static CompletableFuture<GroupSpec> openArena(AetherAPI aether) {
        aether.getPlayerAPI().broadcastToGroup("Lobby", PlayerMessage.title("<gold>Arena", "opens now"));
        aether.getServerAPI().create("Arena");
        return aether.getGroupAPI().edit("Arena", group -> group.instances(2, 8).maintenance(false).message("kicked", "<red>Game over"));
    }

    @Override
    public void onEnable(ModuleContext context) {
        greeting = context.config(Config.class).greeting();
    }

    public static void main(String[] args) throws Exception {
        var module = new Consumer();
        module.onEnable(new TestModuleContext("{\"greeting\": \"hello\"}"));
        check(module.greeting.equals("hello"), "module API");
        check(!AetherAPI.isAvailable(), "bridge API");
        check(AetherProxyAPI.class.isInterface(), "proxy API");
        check(GroupBuilder.server("Arena", "26.3").instances(1, 4).build().maxServers() == 4, "group builder");
        try (var client = AetherClient.builder().url("http://localhost:1").token("none").build()) {
            check(client.servers() != null, "SDK");
        }
        System.out.println("The libraries work.");
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError(what);
        }
    }
}
