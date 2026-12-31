package com.example;

import cloud.aether.bridge.api.AetherAPI;
import cloud.aether.module.AetherModule;
import cloud.aether.module.ModuleContext;
import cloud.aether.module.testing.TestModuleContext;
import cloud.aether.proxy.api.AetherProxyAPI;
import cloud.aether.sdk.AetherClient;

/** Uses every library that is meant to be added directly, as a program outside of this repository does. */
public final class Consumer implements AetherModule {
    record Config(String greeting) {
    }

    private String greeting;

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
