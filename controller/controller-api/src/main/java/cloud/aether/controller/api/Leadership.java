package cloud.aether.controller.api;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.core.RedisEventRelay;
import cloud.aether.controller.database.LeaderElection;
import cloud.aether.controller.network.NodeServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;

/**
 * Lets exactly one controller act. A controller starts as standby and takes over when it gets the database lock. When it
 * loses the lock it ends its process at once: that is the only way to be sure that nothing of it keeps acting.
 */
@Component
class Leadership implements SmartLifecycle {
    private static final Logger LOG = LoggerFactory.getLogger(Leadership.class);
    private static final int EXIT_LEADERSHIP_LOST = 70;

    private final LeaderElection election;
    private final ControllerCore core;
    private final NodeServer nodes;
    private final ControllerConfig config;
    private final ControllerApplication.ControllerId id;
    private final ModuleHost modules;
    private final Instant startedAt = Instant.now();
    private volatile boolean running;
    private volatile boolean leading;
    private volatile boolean started;
    private volatile RedisEventRelay redis;
    private Thread thread;

    Leadership(LeaderElection election, ControllerCore core, NodeServer nodes, ControllerConfig config, ControllerApplication.ControllerId id, ModuleHost modules) {
        this.election = election;
        this.core = core;
        this.nodes = nodes;
        this.config = config;
        this.id = id;
        this.modules = modules;
    }

    @Override
    public void start() {
        running = true;
        if (config.redis() != null && config.redis().url() != null) {
            redis = new RedisEventRelay(config.redis().url(), id.instance(), core.events());
        }
        // One attempt right away, so that a single controller is ready as soon as the process says so.
        if (election.tryAcquire()) {
            lead();
        } else {
            LOG.info("Another controller leads; {} is on standby", id.name());
        }
        started = true;
        thread = Thread.ofPlatform().name("aether-leadership").daemon().start(this::run);
    }

    private void createFirstAccount() {
        var chosen = System.getenv("AETHER_ADMIN_PASSWORD");
        core.accounts().bootstrap("admin", chosen).ifPresent(password -> {
            if (password.equals(chosen)) {
                LOG.info("Created the account 'admin' with the password from AETHER_ADMIN_PASSWORD");
                return;
            }
            var file = config.data().resolve("initial-admin-password");
            try {
                java.nio.file.Files.deleteIfExists(file);
                cloud.aether.common.crypto.SecretBox.writePrivate(file, password + "\n");
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot write " + file, e);
            }
            LOG.warn("Created the account 'admin'. Its password is in {}; change it after the first login and delete the file.", file);
        });
    }

    private void run() {
        while (running) {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return;
            }
            if (!running) {
                return;
            }
            if (leading) {
                if (!election.isStillLeader()) {
                    LOG.error("Lost the leadership; ending this process so that it cannot interfere with the new leader");
                    Runtime.getRuntime().halt(EXIT_LEADERSHIP_LOST);
                }
            } else if (election.tryAcquire()) {
                lead();
            }
        }
    }

    private void lead() {
        createFirstAccount();
        core.controlPlane().start();
        try {
            nodes.start(config.nodes().bind(), Math.max(0, config.nodes().port()), election.epoch(), core.nodeEvents());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot listen for nodes on " + config.nodes().bind() + ":" + config.nodes().port(), e);
        }
        leading = true;
        modules.start();
    }

    /** Whether the first attempt to lead is over, so that being on standby is a result and not just the beginning. */
    boolean isStarted() {
        return started;
    }

    boolean isLeading() {
        return leading;
    }

    void require() {
        if (!leading) {
            throw new AetherException(ErrorCode.NOT_LEADER, "This controller is on standby; use the leading one");
        }
    }

    long epoch() {
        return leading ? election.epoch() : 0;
    }

    Instant startedAt() {
        return startedAt;
    }

    /** Null without Redis, otherwise whether it answers. */
    Boolean redisHealthy() {
        var relay = redis;
        return relay == null ? null : relay.isHealthy();
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
        modules.stop();
        var relay = redis;
        if (relay != null) {
            try {
                relay.close();
            } catch (Exception e) {
                LOG.debug("Closing Redis failed", e);
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
