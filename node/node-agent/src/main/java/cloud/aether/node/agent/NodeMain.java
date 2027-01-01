package cloud.aether.node.agent;

import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.config.ConfigException;
import cloud.aether.common.config.ConfigLoader;
import cloud.aether.node.process.ConsoleScreens;
import cloud.aether.protocol.Connection;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

/** Command line of the node agent. */
@Command(name = "aether-node", description = "AETHER node agent", mixinStandardHelpOptions = true, versionProvider = NodeMain.Version.class,
    subcommands = {NodeMain.Run.class, NodeMain.Enroll.class, NodeMain.Screen.class})
public final class NodeMain implements Runnable {
    /** Tells the service manager that the exit was intended to be followed by a restart. */
    static final int EXIT_RESTART = 75;
    /** The operator has to do something first, so that starting again would not help. */
    static final int EXIT_CONFIG = 78;

    static final class Version implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"aether-node " + AetherVersion.current()};
        }
    }

    @Option(names = "--config", scope = CommandLine.ScopeType.INHERIT, defaultValue = "${env:AETHER_CONFIG_FILE:-/etc/aether/node.yml}",
        description = "Configuration file (default: ${DEFAULT-VALUE})")
    private Path config;

    private NodeConfig load() {
        var loaded = new ConfigLoader("AETHER_NODE", System.getenv()).load(config, NodeConfig.class);
        System.setProperty("aether.log.dir", loaded.data().resolve("logs").toString());
        return loaded;
    }

    @Override
    public void run() {
        CommandLine.usage(this, System.out);
    }

    @Command(name = "run", description = "Run the agent", mixinStandardHelpOptions = true)
    static final class Run implements Callable<Integer> {
        @CommandLine.ParentCommand
        private NodeMain main;

        @Override
        public Integer call() throws Exception {
            var config = main.load();
            if (NodeIdentity.load(config).isEmpty()) {
                throw new ConfigException("This node is not enrolled. Run 'aether-node enroll' with a token from 'aether root register'", null);
            }
            var end = new CountDownLatch(1);
            var exitCode = new java.util.concurrent.atomic.AtomicInteger();
            var agent = new NodeAgent(config, Connection.Options.DEFAULT, () -> {
                exitCode.set(EXIT_RESTART);
                end.countDown();
            });
            var closed = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                end.countDown();
                try {
                    closed.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "aether-shutdown"));
            try {
                agent.start();
                end.await();
            } finally {
                agent.close();
                closed.countDown();
            }
            return exitCode.get();
        }
    }

    @Command(name = "enroll", description = "Join this machine to an AETHER network", mixinStandardHelpOptions = true)
    static final class Enroll implements Callable<Integer> {
        @CommandLine.ParentCommand
        private NodeMain main;
        @Option(names = "--controller", required = true, description = "Address of the controller's node port, host:port")
        private String controller;
        @Option(names = "--token", required = true, interactive = true, arity = "0..1", description = "Enrollment token from 'aether root register'")
        private String token;

        @Override
        public Integer call() throws Exception {
            if (!controller.matches("\\S+:\\d{1,5}")) {
                throw AetherException.invalid("--controller must be host:port");
            }
            NodeAgent.enroll(main.load(), controller, token);
            System.out.println("Enrolled. Start the agent with: systemctl enable --now aether-node");
            return 0;
        }
    }

    @Command(name = "screen", description = "Open the console of a running server or proxy on this machine, or list all of them", mixinStandardHelpOptions = true,
        footer = {"", "Leave the console with Ctrl-A, then D. The server keeps running."})
    static final class Screen implements Callable<Integer> {
        @CommandLine.ParentCommand
        private NodeMain main;
        @CommandLine.Parameters(arity = "0..1", description = "Name of the server or proxy. Without it, the names are listed")
        private String name;

        @Override
        public Integer call() throws Exception {
            // First, because it says where to log.
            var config = main.load();
            var screens = new ConsoleScreens(config.screens());
            if (!ConsoleScreens.isInstalled()) {
                throw AetherException.conflict("screen is not installed. Install it with 'sudo apt-get install screen'; a minute later the consoles are here");
            }
            if (name == null) {
                var sessions = screens.sessions();
                sessions.forEach(session -> System.out.println(session.name()));
                if (sessions.isEmpty()) {
                    System.err.println("No server is running on this machine");
                }
                return 0;
            }
            var session = screens.find(name).orElseThrow(() -> AetherException.conflict("There is no console of '" + name
                + "' on this machine. 'aether-node screen' lists all. Servers started before version 1.2 get one with their next start"));
            return screens.attach(session);
        }
    }

    public static void main(String[] args) {
        int code = new CommandLine(new NodeMain()).setExecutionExceptionHandler((e, line, result) -> {
            if (e instanceof ConfigException || AetherException.unwrap(e) instanceof AetherException || e instanceof java.io.IOException) {
                System.err.println("Error: " + AetherException.describe(e));
            } else {
                e.printStackTrace();
            }
            return e instanceof ConfigException ? EXIT_CONFIG : 1;
        }).execute(args);
        System.exit(code);
    }
}
