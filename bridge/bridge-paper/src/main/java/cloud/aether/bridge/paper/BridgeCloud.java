package cloud.aether.bridge.paper;

import cloud.aether.bridge.api.CloudManager;
import cloud.aether.bridge.api.CloudMessage;
import cloud.aether.bridge.api.MessageTarget;
import cloud.aether.bridge.api.Subscription;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.util.Json;
import cloud.aether.link.LinkClient;
import cloud.aether.protocol.message.NodeMessages;
import org.slf4j.Logger;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

final class BridgeCloud implements CloudManager {
    private static final int MAX_PAYLOAD = 60_000;

    private record Receiver(String channel, Consumer<CloudMessage> handler, SerialExecutor executor) {
    }

    private final Logger log;
    private final Subscriptions subscriptions;
    private final LinkClient link;
    private final List<Receiver> receivers = new CopyOnWriteArrayList<>();

    BridgeCloud(Logger log, Subscriptions subscriptions, LinkClient link) {
        this.log = log;
        this.subscriptions = subscriptions;
        this.link = link;
    }

    @Override
    public boolean isConnected() {
        return link.isConnected();
    }

    @Override
    public String getVersion() {
        return AetherVersion.current();
    }

    @Override
    public boolean publish(String channel, MessageTarget target, String payload) {
        if (channel.isBlank() || channel.length() > 128) {
            throw new IllegalArgumentException("The name of a channel has 1 to 128 characters");
        }
        if (payload.length() > MAX_PAYLOAD) {
            throw new IllegalArgumentException("A message has at most " + MAX_PAYLOAD + " characters, this one has " + payload.length());
        }
        return link.publish(channel, target.group(), target.server(), Json.tree(payload));
    }

    @Override
    public Subscription receive(String channel, Consumer<CloudMessage> handler) {
        var receiver = new Receiver(channel, handler, new SerialExecutor(log));
        receivers.add(receiver);
        return subscriptions.track(handler, () -> receivers.remove(receiver));
    }

    void deliver(NodeMessages.CloudMessage message) {
        var payload = message.payload();
        var text = payload == null ? "" : payload.isString() ? payload.stringValue() : payload.toString();
        for (var receiver : receivers) {
            if (receiver.channel.equals(message.channel())) {
                receiver.executor.execute(() -> receiver.handler.accept(new CloudMessage(message.channel(), message.sourceInstance(), text)));
            }
        }
    }
}
