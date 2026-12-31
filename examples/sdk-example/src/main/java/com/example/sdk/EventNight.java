package com.example.sdk;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceView;
import cloud.aether.sdk.AetherClient;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Prepares servers before an event starts: fixes the size of a group, waits until all of its servers accept players, and
 * tells everyone in the group. {@code auto} as the count returns the group to automatic scaling afterwards.
 *
 * <p>Arguments: group and count. Needs a token with {@code groups.read}, {@code groups.write}, {@code instances.read} and {@code instances.console}.
 */
public final class EventNight {
    private EventNight() {
    }

    public static void main(String[] args) throws InterruptedException {
        if (args.length != 2) {
            System.err.println("Usage: EventNight <group> <count|auto>");
            System.exit(2);
        }
        try (var aether = NetworkWatch.connect()) {
            if (args[1].equals("auto")) {
                aether.groups().scale(args[0], null).join();
                System.out.println(args[0] + " scales automatically again");
                return;
            }
            prepare(aether, args[0], Integer.parseInt(args[1]));
        }
    }

    private static void prepare(AetherClient aether, String group, int count) throws InterruptedException {
        var ready = new CountDownLatch(1);
        // Subscribed before the change, so that no start is missed.
        aether.events().on(EventTypes.SERVER_STARTED, InstanceView.class, server -> {
            if (server.group().equals(group)) {
                System.out.println(server.name() + " is ready");
                if (running(aether, group) >= count) {
                    ready.countDown();
                }
            }
        });
        aether.groups().scale(group, count).join();
        if (running(aether, group) >= count || ready.await(5, TimeUnit.MINUTES)) {
            aether.groups().instances(group).join().stream().filter(s -> s.state() == InstanceState.RUNNING)
                .forEach(s -> aether.servers().command(s.id(), "say The event starts now!").join());
            System.out.println("All " + count + " servers are ready");
        } else {
            // The reasons are on the servers themselves, for example that no root has enough memory left.
            aether.groups().instances(group).join().stream().filter(s -> s.lastError() != null).forEach(s -> System.err.println(s.name() + ": " + s.lastError()));
            System.exit(1);
        }
    }

    private static long running(AetherClient aether, String group) {
        return aether.groups().instances(group).join().stream().filter(s -> s.state() == InstanceState.RUNNING).count();
    }
}
