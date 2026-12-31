package cloud.aether.protocol;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * A full-duplex message connection over a socket (TLS between nodes and controllers, loopback between nodes and plugins).
 *
 * <p>A frame is a four byte length followed by a JSON {@link Envelope}. One virtual thread reads, one writes and one
 * delivers events in order; requests run concurrently. Pings keep the connection alive, and a peer that stays silent for
 * the read timeout is considered gone.
 */
public final class Connection implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(Connection.class);
    private static final int QUEUE_LIMIT = 10_000;
    private static final int MAX_CONCURRENT_REQUESTS = 256;

    public record Options(Duration pingInterval, Duration readTimeout, Duration requestTimeout) {
        public static final Options DEFAULT = new Options(Duration.ofSeconds(5), Duration.ofSeconds(20), Duration.ofSeconds(30));
    }

    private final Socket socket;
    private final Options options;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final LinkedBlockingQueue<Envelope> outbound = new LinkedBlockingQueue<>(QUEUE_LIMIT);
    private final Map<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableFuture<Void> closeFuture = new CompletableFuture<>();
    private final Semaphore requestSlots = new Semaphore(MAX_CONCURRENT_REQUESTS);
    private final ExecutorService requestExecutor;
    private final ExecutorService eventExecutor;
    private volatile int maxFrame = Protocol.MAX_FRAME_UNAUTHENTICATED;
    private volatile LongConsumer ackListener = seq -> { };
    private volatile AtomicLong lastReliable;
    private volatile String closeReason;

    public Connection(Socket socket, Options options) throws IOException {
        this.socket = socket;
        this.options = options;
        socket.setTcpNoDelay(true);
        socket.setSoTimeout((int) options.readTimeout().toMillis());
        this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 32 * 1024));
        this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream(), 32 * 1024));
        var name = "aether-conn-" + socket.getPort();
        this.requestExecutor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name(name + "-req-", 0).factory());
        this.eventExecutor = Executors.newSingleThreadExecutor(Thread.ofVirtual().name(name + "-events").factory());
    }

    /** Starts reading and writing. {@code context} is passed to every handler. */
    public <C> void start(C context, Dispatcher<C> dispatcher) {
        Thread.ofVirtual().name("aether-conn-" + socket.getPort() + "-write").start(this::writeLoop);
        Thread.ofVirtual().name("aether-conn-" + socket.getPort() + "-read").start(() -> readLoop(context, dispatcher));
    }

    /** Lifts the frame limit for unauthenticated peers. */
    public void markAuthenticated() {
        maxFrame = Protocol.MAX_FRAME;
    }

    public void onAck(LongConsumer listener) {
        ackListener = listener;
    }

    /**
     * Skips acknowledged events that were already handled. {@code lastSeen} holds the highest sequence number of the peer
     * and outlives this connection, because a reconnecting peer repeats everything it got no acknowledgement for.
     */
    public void deduplicate(AtomicLong lastSeen) {
        lastReliable = lastSeen;
    }

    public <T> CompletableFuture<T> request(Object message, Class<T> responseType) {
        return request(message, responseType, options.requestTimeout());
    }

    public <T> CompletableFuture<T> request(Object message, Class<T> responseType, Duration timeout) {
        var id = Long.toString(ids.incrementAndGet(), 36);
        var response = new CompletableFuture<JsonNode>();
        pending.put(id, response);
        if (closed.get() || !offer(new Envelope(Envelope.Kind.REQUEST, id, Messages.nameOf(message.getClass()), null, Json.tree(message)))) {
            response.completeExceptionally(closedException());
        }
        return response.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).handle((body, error) -> {
            pending.remove(id);
            if (error instanceof TimeoutException) {
                throw new AetherException(ErrorCode.TIMEOUT, "No answer to '" + Messages.nameOf(message.getClass()) + "' within " + timeout.toSeconds() + "s");
            }
            if (error != null) {
                throw error instanceof RuntimeException runtime ? runtime : new AetherException(ErrorCode.INTERNAL, error.getMessage(), error);
            }
            return responseType == Void.class || body == null ? null : Json.mapper().treeToValue(body, responseType);
        });
    }

    /** Sends an event without delivery guarantee. Returns false when the connection cannot take it. */
    public boolean send(Object message) {
        return offer(new Envelope(Envelope.Kind.EVENT, null, Messages.nameOf(message.getClass()), null, Json.tree(message)));
    }

    /** Sends high-volume data that may be dropped when the peer is slow, such as console lines. */
    public boolean sendDroppable(Object message) {
        return outbound.size() < QUEUE_LIMIT / 2 && send(message);
    }

    /** Sends an event that the peer acknowledges through {@link #onAck}. */
    public boolean sendReliable(long seq, String type, JsonNode body) {
        return offer(new Envelope(Envelope.Kind.EVENT, null, type, seq, body));
    }

    public boolean isOpen() {
        return !closed.get();
    }

    public String remoteAddress() {
        return socket.getInetAddress() == null ? "unknown" : socket.getInetAddress().getHostAddress();
    }

    /** Runs {@code action} once the connection is closed, with the reason. */
    public void onClose(Consumer<String> action) {
        closeFuture.whenComplete((ignored, error) -> action.accept(closeReason));
    }

    @Override
    public void close() {
        close("closed locally");
    }

    public void close(String reason) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        closeReason = reason;
        try {
            socket.close();
        } catch (IOException e) {
            LOG.debug("Closing a socket failed", e);
        }
        requestExecutor.shutdownNow();
        eventExecutor.shutdown();
        var error = closedException();
        pending.values().forEach(f -> f.completeExceptionally(error));
        closeFuture.complete(null);
    }

    private AetherException closedException() {
        return new AetherException(ErrorCode.NODE_UNAVAILABLE, "Connection closed" + (closeReason == null ? "" : ": " + closeReason));
    }

    private boolean offer(Envelope envelope) {
        if (closed.get()) {
            return false;
        }
        if (!outbound.offer(envelope)) {
            // A peer that does not drain its socket would otherwise exhaust our memory.
            close("peer is too slow");
            return false;
        }
        return true;
    }

    private void writeLoop() {
        try {
            while (!closed.get()) {
                var next = outbound.poll(options.pingInterval().toMillis(), TimeUnit.MILLISECONDS);
                write(next == null ? new Envelope(Envelope.Kind.PING, null, null, null, null) : next);
                if (outbound.isEmpty()) {
                    out.flush();
                }
            }
        } catch (IOException e) {
            close("write failed: " + e.getMessage());
        } catch (InterruptedException e) {
            close("interrupted");
        }
    }

    private void write(Envelope envelope) throws IOException {
        var data = Json.mapper().writeValueAsBytes(envelope);
        if (data.length > Protocol.MAX_FRAME) {
            LOG.error("Dropped a {} frame of {} bytes: above the protocol limit", envelope.type(), data.length);
            var waiting = envelope.id() == null ? null : pending.get(envelope.id());
            if (envelope.kind() == Envelope.Kind.REQUEST && waiting != null) {
                waiting.completeExceptionally(new AetherException(ErrorCode.INVALID_REQUEST, "Message is too large"));
            } else if (envelope.kind() == Envelope.Kind.RESPONSE) {
                write(error(envelope.id(), envelope.type(), new AetherException(ErrorCode.INVALID_REQUEST, "The answer is too large")));
            }
            return;
        }
        out.writeInt(data.length);
        out.write(data);
    }

    private <C> void readLoop(C context, Dispatcher<C> dispatcher) {
        try {
            while (!closed.get()) {
                int length = in.readInt();
                if (length <= 0 || length > maxFrame) {
                    close("protocol violation: frame of " + length + " bytes");
                    return;
                }
                handle(Json.mapper().readValue(in.readNBytes(length), Envelope.class), context, dispatcher);
            }
        } catch (EOFException e) {
            close("closed by peer");
        } catch (SocketTimeoutException e) {
            close("no traffic for " + options.readTimeout().toSeconds() + "s");
        } catch (IOException e) {
            close("read failed: " + e.getMessage());
        } catch (JacksonException e) {
            close("protocol violation: malformed frame");
        }
    }

    private <C> void handle(Envelope message, C context, Dispatcher<C> dispatcher) {
        if (message.kind() == null) {
            return; // A frame kind of a newer version.
        }
        switch (message.kind()) {
            case PING -> offer(new Envelope(Envelope.Kind.PONG, null, null, null, null));
            case PONG -> { }
            case ACK -> {
                if (message.seq() != null) {
                    ackListener.accept(message.seq());
                }
            }
            case RESPONSE -> complete(message, null);
            case ERROR -> complete(message, new AetherException(
                ErrorCode.parse(message.body().path("code").asString("")), message.body().path("message").asString("Request failed")));
            case REQUEST -> handleRequest(message, context, dispatcher);
            case EVENT -> submit(eventExecutor, () -> {
                var seen = message.seq() == null ? null : lastReliable;
                if (seen != null && closed.get()) {
                    return; // The peer repeats it on its next connection, which may already be handling events.
                }
                if (seen != null && message.seq() <= seen.get()) {
                    offer(new Envelope(Envelope.Kind.ACK, null, null, message.seq(), null));
                    return;
                }
                try {
                    if (!dispatcher.event(context, message.type(), message.body())) {
                        LOG.debug("Ignored unknown event '{}'", message.type());
                    }
                } catch (RuntimeException e) {
                    LOG.error("Handling event '{}' failed", message.type(), e);
                }
                if (message.seq() != null) {
                    if (seen != null) {
                        seen.set(message.seq());
                    }
                    offer(new Envelope(Envelope.Kind.ACK, null, null, message.seq(), null));
                }
            });
        }
    }

    private <C> void handleRequest(Envelope message, C context, Dispatcher<C> dispatcher) {
        if (!requestSlots.tryAcquire()) {
            offer(error(message.id(), message.type(), new AetherException(ErrorCode.RATE_LIMITED, "Too many concurrent requests")));
            return;
        }
        boolean accepted = submit(requestExecutor, () -> {
            try {
                var result = dispatcher.request(context, message.type(), message.body());
                if (result instanceof CompletableFuture<?> future) {
                    result = future.join();
                }
                offer(new Envelope(Envelope.Kind.RESPONSE, message.id(), message.type(), null, result == null ? null : Json.tree(result)));
            } catch (RuntimeException e) {
                offer(error(message.id(), message.type(), AetherException.unwrap(e)));
            } finally {
                requestSlots.release();
            }
        });
        if (!accepted) {
            requestSlots.release();
        }
    }

    private static Envelope error(String id, String type, Throwable failure) {
        var code = ErrorCode.INTERNAL;
        var text = "Internal error";
        if (failure instanceof AetherException known) {
            code = known.code();
            text = known.getMessage();
        } else {
            LOG.error("Request '{}' failed", type, failure);
        }
        return new Envelope(Envelope.Kind.ERROR, id, type, null, Json.tree(Map.of("code", code.name(), "message", text)));
    }

    private static boolean submit(ExecutorService executor, Runnable task) {
        try {
            executor.execute(task);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    private void complete(Envelope message, RuntimeException failure) {
        var waiting = message.id() == null ? null : pending.get(message.id());
        if (waiting == null) {
            LOG.debug("Answer for an unknown or timed out request {}", message.id());
        } else if (failure != null) {
            waiting.completeExceptionally(failure);
        } else {
            waiting.complete(message.body());
        }
    }
}
