package cloud.aether.proxy.velocity;

import cloud.aether.protocol.message.Backends;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationsTest {
    @TempDir
    Path directory;
    private final ProxyServer proxy = mock(ProxyServer.class);
    private final Player admin = mock(Player.class);
    private final Player player = mock(Player.class);
    private final List<String> read = new ArrayList<>();

    @BeforeEach
    void players() {
        when(admin.hasPermission(Notifications.PERMISSION)).thenReturn(true);
        doAnswer(call -> read.add(PlainTextComponentSerializer.plainText().serialize(call.getArgument(0)))).when(admin).sendMessage(any(Component.class));
        when(proxy.getAllPlayers()).thenReturn(List.of(admin, player));
    }

    private static Backends.Snapshot running(String... names) {
        return running(0, false, names);
    }

    private static Backends.Snapshot running(int players, boolean maintenance, String... names) {
        return new Backends.Snapshot(1, Stream.of(names).map(name -> new Backends.Backend("id-" + name, name, "Lobby", "127.0.0.1", 25565, players, 100, 0,
            maintenance, "26.3")).toList(), List.of(), null);
    }

    @Test
    void tellsPlayersWithThePermissionWhatStartsAndStops() throws IOException {
        var notifications = new Notifications(proxy, Settings.load(directory, LoggerFactory.getLogger(NotificationsTest.class)));
        notifications.apply(running("Lobby-1"));
        assertThat(read).as("what was running before the proxy is no news").isEmpty();
        notifications.apply(running("Lobby-1", "Lobby-2"));
        assertThat(read).containsExactly("Server Lobby-2 started.");
        notifications.apply(running(7, true, "Lobby-1", "Lobby-2"));
        assertThat(read).as("neither are players and maintenance").hasSize(1);
        notifications.apply(running("Lobby-2"));
        assertThat(read).containsExactly("Server Lobby-2 started.", "Server Lobby-1 stopped.");
        verify(player, never()).sendMessage(any(Component.class));
    }

    @Test
    void anEmptyTextTurnsAMessageOff() throws IOException {
        Files.writeString(directory.resolve("aether-proxy.properties"), "message.server-started =\nmessage.server-stopped = <red><server> went away\n");
        var notifications = new Notifications(proxy, Settings.load(directory, LoggerFactory.getLogger(NotificationsTest.class)));
        notifications.apply(running());
        notifications.apply(running("Lobby-1"));
        notifications.apply(running());
        assertThat(read).containsExactly("Lobby-1 went away");
    }

    @Test
    void theProxyGroupHasTextsOfItsOwn() throws IOException {
        var settings = Settings.load(directory, LoggerFactory.getLogger(NotificationsTest.class));
        var notifications = new Notifications(proxy, settings);
        settings.apply(new Backends.Snapshot(1, List.of(), List.of(), null, List.of(new Backends.ProxyGroup("Proxy", null, false, true,
            Map.of("server-started", "<green>+ <server>", "server-stopped", "")))), "Proxy");
        notifications.apply(running());
        notifications.apply(running("Lobby-1"));
        notifications.apply(running());
        assertThat(read).containsExactly("+ Lobby-1");
    }
}
