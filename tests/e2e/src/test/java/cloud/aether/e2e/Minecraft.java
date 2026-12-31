package cloud.aether.e2e;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * As much of the protocol of Minecraft 1.21.1 as a player and a server need to meet through a real proxy: status, login with
 * Velocity's player information forwarding, configuration, switching servers, plugin messages and transfers.
 */
final class Minecraft {
    private static final int PROTOCOL = 767;

    private Minecraft() {
    }

    /** One connection, exchanging uncompressed packets. */
    private static final class Wire implements AutoCloseable {
        interface Body {
            void write(DataOutputStream out) throws IOException;
        }

        final Socket socket;
        private final DataInputStream in;

        Wire(Socket socket) throws IOException {
            this.socket = socket;
            socket.setTcpNoDelay(true);
            in = new DataInputStream(socket.getInputStream());
        }

        synchronized void send(int id, Body body) throws IOException {
            var packet = new ByteArrayOutputStream();
            var out = new DataOutputStream(packet);
            varInt(out, id);
            body.write(out);
            var frame = new ByteArrayOutputStream();
            varInt(new DataOutputStream(frame), packet.size());
            packet.writeTo(frame);
            socket.getOutputStream().write(frame.toByteArray());
        }

        DataInputStream read() throws IOException {
            var data = new byte[varInt(in)];
            in.readFully(data);
            return new DataInputStream(new ByteArrayInputStream(data));
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    static void varInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.writeByte(value & 0x7F | 0x80);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    static int varInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int next = in.readUnsignedByte();
            value |= (next & 0x7F) << shift;
            if ((next & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException("bad number");
    }

    static void string(DataOutputStream out, String value) throws IOException {
        var bytes = value.getBytes(StandardCharsets.UTF_8);
        varInt(out, bytes.length);
        out.write(bytes);
    }

    static String string(DataInputStream in) throws IOException {
        return new String(in.readNBytes(varInt(in)), StandardCharsets.UTF_8);
    }

    private static void uuid(DataOutputStream out, UUID uuid) throws IOException {
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
    }

    // ---- server --------------------------------------------------------------------------------------------------

    /** Accepts players that come from a proxy which knows the forwarding secret. */
    static final class Server {
        interface Listener {
            void joined(UUID uuid, String name);

            void left(UUID uuid, String name);
        }

        private record Session(UUID uuid, String name, Wire wire) {
        }

        private final String name;
        private final String secret;
        private final Listener listener;
        private final Map<String, Session> players = new ConcurrentHashMap<>();

        Server(String name, String secret, Listener listener) {
            this.name = name;
            this.secret = secret;
            this.listener = listener;
        }

        void run(ServerSocket socket) {
            while (!socket.isClosed()) {
                try {
                    var wire = new Wire(socket.accept());
                    Thread.ofVirtual().start(() -> {
                        try (wire) {
                            serve(wire);
                        } catch (EOFException | java.net.SocketException e) {
                            // Gone.
                        } catch (Exception e) {
                            System.out.println("connection failed: " + e);
                        }
                    });
                } catch (IOException e) {
                    return;
                }
            }
        }

        private void serve(Wire wire) throws Exception {
            var handshake = wire.read();
            varInt(handshake);
            int protocol = varInt(handshake);
            string(handshake);
            handshake.readUnsignedShort();
            if (varInt(handshake) == 1) {
                wire.read();
                wire.send(0, out -> string(out, "{\"version\":{\"name\":\"1.21.1\",\"protocol\":" + protocol + "},\"players\":{\"max\":100,\"online\":0},\"description\":\"\"}"));
                var ping = wire.read();
                varInt(ping);
                long number = ping.readLong();
                wire.send(1, out -> out.writeLong(number));
                return;
            }
            wire.read();
            wire.send(0x04, out -> {
                varInt(out, 1);
                string(out, "velocity:player_info");
            });
            var forwarded = wire.read();
            varInt(forwarded);
            varInt(forwarded);
            if (!forwarded.readBoolean()) {
                throw new IOException("the proxy forwards nothing");
            }
            var signature = forwarded.readNBytes(32);
            var data = forwarded.readAllBytes();
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            if (!java.security.MessageDigest.isEqual(signature, mac.doFinal(data))) {
                throw new IOException("the proxy has another forwarding secret");
            }
            var info = new DataInputStream(new ByteArrayInputStream(data));
            varInt(info);
            string(info);
            var uuid = new UUID(info.readLong(), info.readLong());
            var player = string(info);
            wire.send(0x02, out -> {
                uuid(out, uuid);
                string(out, player);
                varInt(out, 0);
                out.writeBoolean(false);
            });
            wire.read();
            wire.send(0x03, out -> { });
            while (varInt(wire.read()) != 0x03) {
                // Settings of the client.
            }
            var session = new Session(uuid, player, wire);
            players.put(player, session);
            wire.send(0x2B, this::world);
            listener.joined(uuid, player);
            try {
                while (true) {
                    wire.read();
                }
            } finally {
                players.remove(player, session);
                listener.left(uuid, player);
            }
        }

        /** The name of the server becomes the name of the world, which is how the client learns where it is. */
        private void world(DataOutputStream out) throws IOException {
            var world = "aether:" + name.toLowerCase(java.util.Locale.ROOT);
            out.writeInt(1);
            out.writeBoolean(false);
            varInt(out, 1);
            string(out, world);
            varInt(out, 100);
            varInt(out, 8);
            varInt(out, 8);
            out.writeBoolean(false);
            out.writeBoolean(true);
            out.writeBoolean(false);
            varInt(out, 0);
            string(out, world);
            out.writeLong(0);
            out.writeByte(0);
            out.writeByte(-1);
            out.writeBoolean(false);
            out.writeBoolean(false);
            out.writeBoolean(false);
            varInt(out, 0);
            out.writeBoolean(false);
        }

        void pluginMessage(String player, String channel, byte[] data) throws IOException {
            players.get(player).wire.send(0x19, out -> {
                string(out, channel);
                out.write(data);
            });
        }

        void kick(String player, String reason) throws IOException {
            var session = players.get(player);
            session.wire.send(0x1D, out -> {
                out.writeByte(8);
                out.writeUTF(reason);
            });
            session.wire.close();
        }

        List<String> names() {
            return List.copyOf(players.keySet());
        }
    }

    // ---- client --------------------------------------------------------------------------------------------------

    /** Description of a server in the server list. */
    static String status(int port) throws IOException {
        try (var wire = new Wire(new Socket("127.0.0.1", port))) {
            handshake(wire, "127.0.0.1", port, 1);
            wire.send(0, out -> { });
            var answer = wire.read();
            varInt(answer);
            return string(answer);
        }
    }

    private static void handshake(Wire wire, String host, int port, int intent) throws IOException {
        wire.send(0, out -> {
            varInt(out, PROTOCOL);
            string(out, host);
            out.writeShort(port);
            varInt(out, intent);
        });
    }

    /** A player. Follows transfers like the real client. */
    static final class Client implements AutoCloseable {
        private final String name;
        private final String host;
        private final AtomicReference<String> server = new AtomicReference<>();
        private final List<String> chat = new CopyOnWriteArrayList<>();
        private final CountDownLatch ended = new CountDownLatch(1);
        private volatile Wire wire;
        private volatile int port;
        private volatile String reason;
        private volatile boolean playing;
        private volatile String tablist = "";

        /** @param host what the player typed as address */
        Client(String name, String host, int port) throws IOException {
            this.name = name;
            this.host = host;
            this.port = port;
            connect(2);
            Thread.ofVirtual().start(this::run);
        }

        private void connect(int intent) throws IOException {
            playing = false;
            var socket = new Socket();
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            wire = new Wire(socket);
            handshake(wire, host, port, intent);
            wire.send(0, out -> {
                string(out, name);
                uuid(out, UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)));
            });
        }

        private void run() {
            try {
                while (true) {
                    try {
                        login();
                        play();
                    } catch (Transfer transfer) {
                        wire.close();
                        port = transfer.port;
                        connect(3);
                    }
                }
            } catch (IOException e) {
                if (reason == null) {
                    reason = "connection lost: " + e;
                }
            } finally {
                server.set(null);
                ended.countDown();
            }
        }

        private static final class Transfer extends IOException {
            final int port;

            Transfer(int port) {
                super("transfer");
                this.port = port;
            }
        }

        private void login() throws IOException {
            while (true) {
                var packet = wire.read();
                switch (varInt(packet)) {
                    case 0x00 -> disconnected(string(packet));
                    case 0x02 -> {
                        wire.send(0x03, out -> { });
                        configure();
                        return;
                    }
                    default -> throw new IOException("unexpected packet while logging in");
                }
            }
        }

        private void disconnected(String text) throws IOException {
            reason = text;
            throw new EOFException("disconnected");
        }

        private void configure() throws IOException {
            wire.send(0x00, out -> {
                string(out, "en_us");
                out.writeByte(8);
                varInt(out, 0);
                out.writeBoolean(true);
                out.writeByte(0x7F);
                varInt(out, 1);
                out.writeBoolean(false);
                out.writeBoolean(true);
            });
            while (true) {
                var packet = wire.read();
                switch (varInt(packet)) {
                    case 0x02 -> disconnected(new String(packet.readAllBytes(), StandardCharsets.UTF_8));
                    case 0x03 -> {
                        wire.send(0x03, out -> { });
                        return;
                    }
                    case 0x04 -> {
                        long id = packet.readLong();
                        wire.send(0x04, out -> out.writeLong(id));
                    }
                    case 0x0B -> transfer(packet);
                    default -> { }
                }
            }
        }

        private static void transfer(DataInputStream packet) throws IOException {
            string(packet);
            throw new Transfer(varInt(packet));
        }

        private void play() throws IOException {
            while (true) {
                var packet = wire.read();
                switch (varInt(packet)) {
                    case 0x1D -> disconnected(new String(packet.readAllBytes(), StandardCharsets.UTF_8));
                    case 0x26 -> {
                        long id = packet.readLong();
                        wire.send(0x18, out -> out.writeLong(id));
                    }
                    case 0x2B -> {
                        packet.readInt();
                        packet.readBoolean();
                        varInt(packet);
                        server.set(string(packet).substring("aether:".length()));
                        playing = true;
                    }
                    case 0x69 -> {
                        wire.send(0x0C, out -> { });
                        configure();
                    }
                    case 0x6C -> chat.add(new String(packet.readAllBytes(), StandardCharsets.UTF_8));
                    case 0x6D -> tablist = new String(packet.readAllBytes(), StandardCharsets.UTF_8);
                    case 0x73 -> transfer(packet);
                    default -> { }
                }
            }
        }

        /** Header and footer of the list of players, with some bytes of their encoding. */
        String tablist() {
            return tablist;
        }

        /** Name of the server the player is on in lower case, or null. */
        String server() {
            return playing ? server.get() : null;
        }

        int port() {
            return port;
        }

        List<String> chat() {
            return chat;
        }

        void command(String command) throws IOException {
            wire.send(0x04, out -> string(out, command));
        }

        /** What the player was told at the end, waiting for it. */
        String reason() throws InterruptedException {
            if (!ended.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError(name + " is still connected to " + server());
            }
            return reason;
        }

        @Override
        public void close() throws IOException {
            wire.close();
        }
    }
}
