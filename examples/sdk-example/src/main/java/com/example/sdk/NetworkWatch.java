package com.example.sdk;

import cloud.aether.api.model.AlertView;
import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.SystemStatistics;
import cloud.aether.sdk.AetherApiException;
import cloud.aether.sdk.AetherClient;

import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;

/**
 * Prints the state of the network and then follows it live until it is stopped.
 *
 * <p>Needs an API token with the permissions {@code system.read}, {@code instances.read},
 * {@code players.read} and {@code monitoring.read}:
 * <pre>{@code
 * AETHER_URL=https://cloud.example.com AETHER_TOKEN=... ./gradlew :examples:sdk-example:run
 * }</pre>
 */
public final class NetworkWatch {
    private NetworkWatch() {
    }

    public static void main(String[] args) throws InterruptedException {
        try (var aether = connect()) {
            var events = aether.events();
            // Runs after every connect. Nothing is repeated after an interruption, so read the current state again.
            events.onConnected(() -> printOverview(aether));
            events.onError(error -> System.err.println("The controller refused: " + error.getMessage()));

            events.on(EventTypes.SERVER_STARTED, InstanceView.class, server ->
                System.out.printf("+ %s is ready on %s (Minecraft %s)%n", server.name(), server.rootName(), server.minecraftVersion()));
            events.on(EventTypes.SERVER_CRASHED, InstanceView.class, server -> System.out.printf("! %s crashed: %s%n", server.name(), server.lastError()));
            events.on(EventTypes.PLAYER_CONNECTED, PlayerView.class, player -> System.out.printf("> %s joined through %s%n", player.name(), player.proxyName()));
            events.on(EventTypes.PLAYER_DISCONNECTED, PlayerView.class, player -> System.out.printf("< %s left%n", player.name()));
            events.on(EventTypes.ALERT_OPENED, AlertView.class, alert ->
                System.out.printf("! %s: %s: %s%n", alert.severity(), alert.subjectName(), alert.message()));

            new CountDownLatch(1).await();
        }
    }

    /** Reads several things at the same time; every call returns a future. */
    private static void printOverview(AetherClient aether) {
        var statistics = aether.system().statistics();
        var servers = aether.servers().list();
        statistics.thenCombine(servers, (totals, list) -> {
            print(totals);
            list.forEach(s -> System.out.printf("  %-20s %-10s %-12s %d players%n", s.name(), s.state(), s.rootName() == null ? "-" : s.rootName(),
                s.stats() == null ? 0 : s.stats().players()));
            return null;
        }).exceptionally(error -> {
            // Every failure is an AetherApiException with a status and a stable code.
            if ((error instanceof CompletionException ? error.getCause() : error) instanceof AetherApiException e) {
                System.err.println(e.code() + ": " + e.getMessage());
            } else {
                error.printStackTrace();
            }
            return null;
        });
    }

    private static void print(SystemStatistics totals) {
        System.out.printf("%d of %d roots online, %d of %d servers running, %d players, %d MiB of %d MiB memory assigned%n", totals.rootsOnline(), totals.roots(),
            totals.serversRunning(), totals.servers(), totals.players(), totals.memoryAllocatedMb(), totals.memoryAllocatableMb());
    }

    static AetherClient connect() {
        return AetherClient.builder().url(environment("AETHER_URL")).token(environment("AETHER_TOKEN")).build();
    }

    private static String environment(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) {
            System.err.println("Set " + name + " first");
            System.exit(2);
        }
        return value;
    }
}
