package cloud.aether.api.model;

import java.util.List;
import java.util.function.Consumer;

/**
 * What players see of the proxies of a group. Changes reach running proxies at once. All texts are MiniMessage.
 *
 * @param motd            texts for the server list, one of them is chosen each time; empty leaves the one of {@code velocity.toml}
 * @param maintenanceMotd the same while the group is in maintenance
 */
public record ProxySpec(Tablist tablist, List<Motd> motd, List<Motd> maintenanceMotd) {
    static final int MAX_TEXT = 2000;
    private static final int MAX_ENTRIES = 50;

    /**
     * Texts above and below the list of players.
     *
     * @param intervalSeconds how often numbers are renewed and the next page is shown
     * @param pages           shown in turn; empty leaves the tab list to the servers
     */
    public record Tablist(Integer intervalSeconds, List<Page> pages) {
        public Tablist {
            intervalSeconds = intervalSeconds == null ? 5 : intervalSeconds;
            pages = pages == null ? List.of() : List.copyOf(pages);
        }
    }

    public record Page(String header, String footer) {
        public Page {
            header = header == null ? "" : header;
            footer = footer == null ? "" : footer;
        }
    }

    /**
     * @param version replaces the number of players, or null to show it
     * @param hover   lines that appear when the mouse is over the number of players
     */
    public record Motd(String firstLine, String secondLine, String version, List<String> hover) {
        public Motd {
            firstLine = firstLine == null ? "" : firstLine;
            secondLine = secondLine == null ? "" : secondLine;
            version = version == null || version.isBlank() ? null : version;
            hover = hover == null ? List.of() : List.copyOf(hover);
        }
    }

    public ProxySpec {
        tablist = tablist == null ? new Tablist(null, null) : tablist;
        motd = motd == null ? List.of() : List.copyOf(motd);
        maintenanceMotd = maintenanceMotd == null ? List.of() : List.copyOf(maintenanceMotd);
    }

    public static ProxySpec defaults() {
        return new ProxySpec(null, null, null);
    }

    void validate(Consumer<String> problems) {
        if (tablist.intervalSeconds() < 1 || tablist.intervalSeconds() > 3600) {
            problems.accept("proxy.tablist.interval-seconds must be between 1 and 3600");
        }
        if (tablist.pages().size() > MAX_ENTRIES) {
            problems.accept("proxy.tablist.pages may have at most " + MAX_ENTRIES + " entries");
        }
        for (var page : tablist.pages()) {
            checkText("proxy.tablist.pages", page.header(), problems);
            checkText("proxy.tablist.pages", page.footer(), problems);
        }
        validate("proxy.motd", motd, problems);
        validate("proxy.maintenance-motd", maintenanceMotd, problems);
    }

    private static void validate(String where, List<Motd> entries, Consumer<String> problems) {
        if (entries.size() > MAX_ENTRIES) {
            problems.accept(where + " may have at most " + MAX_ENTRIES + " entries");
        }
        for (var entry : entries) {
            if (entry.hover().size() > MAX_ENTRIES) {
                problems.accept(where + " may have at most " + MAX_ENTRIES + " lines in hover");
            }
            checkText(where, entry.firstLine(), problems);
            checkText(where, entry.secondLine(), problems);
            checkText(where, entry.version(), problems);
            entry.hover().forEach(line -> checkText(where, line, problems));
        }
    }

    static void checkText(String where, String text, Consumer<String> problems) {
        if (text == null) {
            return;
        }
        if (text.length() > MAX_TEXT) {
            problems.accept(where + " contains a text with more than " + MAX_TEXT + " characters");
        }
        if (text.indexOf('§') >= 0) {
            problems.accept(where + " contains the old color code §; write colors as MiniMessage, such as <red>");
        }
    }
}
