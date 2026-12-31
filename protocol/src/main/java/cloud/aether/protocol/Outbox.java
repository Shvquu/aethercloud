package cloud.aether.protocol;

import cloud.aether.common.util.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import java.util.ArrayDeque;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps events until the peer has acknowledged them, across reconnects. The queue is bounded: during very long outages
 * the oldest events are dropped, which is safe because a reconnecting node also sends a full snapshot.
 */
public final class Outbox {
    private static final Logger LOG = LoggerFactory.getLogger(Outbox.class);

    private record Entry(long seq, String type, JsonNode body) {
    }

    private final int capacity;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private final ReentrantLock lock = new ReentrantLock();
    private long nextSeq = 1;
    private Connection connection;

    public Outbox(int capacity) {
        this.capacity = capacity;
    }

    public void publish(Object message) {
        lock.lock();
        try {
            if (entries.size() >= capacity) {
                var dropped = entries.removeFirst();
                LOG.warn("Outbox is full; dropped event {} ({})", dropped.seq(), dropped.type());
            }
            var entry = new Entry(nextSeq++, Messages.nameOf(message.getClass()), Json.tree(message));
            entries.addLast(entry);
            if (connection != null) {
                connection.sendReliable(entry.seq(), entry.type(), entry.body());
            }
        } finally {
            lock.unlock();
        }
    }

    /** Uses {@code target} from now on and resends everything that is not acknowledged. */
    public void attach(Connection target) {
        lock.lock();
        try {
            connection = target;
            target.onAck(this::acknowledge);
            entries.forEach(e -> target.sendReliable(e.seq(), e.type(), e.body()));
        } finally {
            lock.unlock();
        }
    }

    public void detach(Connection target) {
        lock.lock();
        try {
            if (connection == target) {
                connection = null;
            }
        } finally {
            lock.unlock();
        }
    }

    public int size() {
        lock.lock();
        try {
            return entries.size();
        } finally {
            lock.unlock();
        }
    }

    private void acknowledge(long seq) {
        lock.lock();
        try {
            // The receiver handles events in order, so an acknowledgement covers everything before it.
            while (!entries.isEmpty() && entries.peekFirst().seq() <= seq) {
                entries.removeFirst();
            }
        } finally {
            lock.unlock();
        }
    }
}
