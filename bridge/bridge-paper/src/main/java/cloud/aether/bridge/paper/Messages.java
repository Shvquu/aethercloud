package cloud.aether.bridge.paper;

import cloud.aether.api.model.PlayerMessage;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;

import java.time.Duration;

/** Shows messages of PlayerAPI to players who are on this server without a proxy. */
final class Messages {
    private Messages() {
    }

    static void show(Audience player, PlayerMessage message) {
        if (message.chat() != null) {
            player.sendMessage(render(message.chat()));
        }
        if (message.actionBar() != null) {
            player.sendActionBar(render(message.actionBar()));
        }
        var title = message.title();
        if (title != null) {
            player.showTitle(Title.title(render(title.title()), render(title.subtitle()), Title.Times.times(Duration.ofMillis(title.fadeInMillis()),
                Duration.ofMillis(title.stayMillis()), Duration.ofMillis(title.fadeOutMillis()))));
        }
    }

    /** A text that MiniMessage refuses is shown as it is. */
    private static Component render(String text) {
        if (text == null) {
            return Component.empty();
        }
        try {
            return MiniMessage.miniMessage().deserialize(text);
        } catch (RuntimeException e) {
            return Component.text(text);
        }
    }
}
