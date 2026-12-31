package cloud.aether.controller.database;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Ensures that a single controller manages the network.
 *
 * <p>The leader holds a PostgreSQL advisory lock on a dedicated connection. PostgreSQL releases it when that session
 * ends, so a crashed leader is replaced without manual work. Every term increases the epoch, which nodes use as a fencing
 * token: they refuse a controller whose epoch is older than the newest they have seen.
 */
public final class LeaderElection implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(LeaderElection.class);
    private static final long LOCK_KEY = 0x41455448_4552L; // "AETHER"

    private final Database database;
    private final String controllerId;
    /** Not a monitor: on Java 21 a virtual thread that waits inside one keeps its carrier thread, and all of them could end up waiting. */
    private final ReentrantLock lock = new ReentrantLock();
    private Connection session;
    private long epoch;

    public LeaderElection(Database database, String controllerId) {
        this.database = database;
        this.controllerId = controllerId;
    }

    /** Tries to become leader. Returns true when this controller holds the lock afterwards. */
    public boolean tryAcquire() {
        lock.lock();
        try {
            if (session != null) {
                return true;
            }
            Connection candidate = null;
            try {
                candidate = database.openDedicated();
                try (var lock = candidate.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
                    lock.setLong(1, LOCK_KEY);
                    try (var result = lock.executeQuery()) {
                        result.next();
                        if (!result.getBoolean(1)) {
                            candidate.close();
                            return false;
                        }
                    }
                }
                // Starting from the time keeps terms increasing even after the database was restored from a backup.
                try (var term = candidate.prepareStatement("""
                    INSERT INTO controller_leader (controller_id, epoch, acquired_at) VALUES (?, extract(epoch FROM now())::bigint, now())
                    ON CONFLICT (singleton) DO UPDATE
                    SET controller_id = excluded.controller_id, epoch = greatest(controller_leader.epoch + 1, excluded.epoch), acquired_at = now()
                    RETURNING epoch""")) {
                    term.setString(1, controllerId);
                    try (var result = term.executeQuery()) {
                        result.next();
                        epoch = result.getLong(1);
                    }
                }
                session = candidate;
                LOG.info("Controller {} leads with epoch {}", controllerId, epoch);
                return true;
            } catch (SQLException e) {
                LOG.warn("Leader election failed: {}", e.getMessage());
                closeQuietly(candidate);
                return false;
            }
        } finally {
            lock.unlock();
        }
    }

    /** Checks that the lock session is alive. A false result means another controller may lead already. */
    public boolean isStillLeader() {
        lock.lock();
        try {
            if (session == null) {
                return false;
            }
            try (var check = session.prepareStatement("SELECT epoch FROM controller_leader")) {
                try (var result = check.executeQuery()) {
                    if (result.next() && result.getLong(1) == epoch) {
                        return true;
                    }
                }
            } catch (SQLException e) {
                LOG.error("Lost the leadership session: {}", e.getMessage());
            }
            close();
            return false;
        } finally {
            lock.unlock();
        }
    }

    public long epoch() {
        lock.lock();
        try {
            return epoch;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            closeQuietly(session);
            session = null;
        } finally {
            lock.unlock();
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                LOG.debug("Closing the leadership session failed", e);
            }
        }
    }
}
