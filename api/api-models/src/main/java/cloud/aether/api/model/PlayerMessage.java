package cloud.aether.api.model;

import cloud.aether.common.config.Validatable;

import java.util.function.Consumer;

/**
 * Something a player sees. Texts use MiniMessage, such as {@code <green>Hello}. Parts that are null are not shown.
 *
 * @param chat      a line in the chat
 * @param actionBar text above the hotbar
 */
public record PlayerMessage(String chat, String actionBar, Title title) implements Validatable {
    private static final int MAX_LENGTH = 8_000;
    private static final int MAX_MILLIS = 600_000;

    /**
     * Large text in the middle of the screen.
     *
     * @param title    may be null for a subtitle alone
     * @param subtitle may be null
     */
    public record Title(String title, String subtitle, Integer fadeInMillis, Integer stayMillis, Integer fadeOutMillis) {
        public Title {
            fadeInMillis = fadeInMillis == null ? 500 : fadeInMillis;
            stayMillis = stayMillis == null ? 3_500 : stayMillis;
            fadeOutMillis = fadeOutMillis == null ? 1_000 : fadeOutMillis;
        }
    }

    public static PlayerMessage chat(String text) {
        return new PlayerMessage(text, null, null);
    }

    public static PlayerMessage actionBar(String text) {
        return new PlayerMessage(null, text, null);
    }

    public static PlayerMessage title(String title, String subtitle) {
        return new PlayerMessage(null, null, new Title(title, subtitle, null, null, null));
    }

    @Override
    public void validate(Consumer<String> problems) {
        if (chat == null && actionBar == null && (title == null || title.title() == null && title.subtitle() == null)) {
            problems.accept("a message needs chat, actionBar or title");
        }
        tooLong(chat, "chat", problems);
        tooLong(actionBar, "actionBar", problems);
        if (title != null) {
            tooLong(title.title(), "title", problems);
            tooLong(title.subtitle(), "subtitle", problems);
            if (invalid(title.fadeInMillis()) || invalid(title.stayMillis()) || invalid(title.fadeOutMillis())) {
                problems.accept("the times of a title must be between 0 and " + MAX_MILLIS + " milliseconds");
            }
        }
    }

    private static boolean invalid(int millis) {
        return millis < 0 || millis > MAX_MILLIS;
    }

    private static void tooLong(String text, String name, Consumer<String> problems) {
        if (text != null && text.length() > MAX_LENGTH) {
            problems.accept(name + " must have at most " + MAX_LENGTH + " characters");
        }
    }
}
