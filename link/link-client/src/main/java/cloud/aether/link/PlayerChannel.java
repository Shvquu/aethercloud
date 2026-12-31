package cloud.aether.link;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Requests of a server to the proxy about one player, sent as plugin message over the connection of that player. The proxy
 * accepts them only from servers, never from clients.
 *
 * @param target name of a server or group; empty for {@link Action#LEAVE}
 */
public record PlayerChannel(Action action, String target) {
    public static final String NAMESPACE = "aether";
    public static final String NAME = "player";
    public static final String ID = NAMESPACE + ":" + NAME;

    public enum Action {
        /** Connect to a server. */
        SERVER,
        /** Connect to the best server of a group. */
        GROUP,
        /** This server is stopping; bring the player to another one. */
        LEAVE
    }

    public byte[] encode() {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(1);
            out.writeUTF(action.name());
            out.writeUTF(target);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /** @throws IOException when it is not a message this version understands */
    public static PlayerChannel decode(byte[] data) throws IOException {
        try (var in = new DataInputStream(new ByteArrayInputStream(data))) {
            in.readByte();
            return new PlayerChannel(Action.valueOf(in.readUTF()), in.readUTF());
        } catch (IllegalArgumentException e) {
            throw new IOException("Unknown action", e);
        }
    }
}
