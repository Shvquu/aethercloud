package cloud.aether.controller.api;

import cloud.aether.common.crypto.SecretBox;
import cloud.aether.common.util.Ids;
import cloud.aether.common.util.Json;
import cloud.aether.controller.core.ControllerCore;
import cloud.aether.controller.database.Database;
import cloud.aether.controller.database.LeaderElection;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.controller.network.NodeServer;
import cloud.aether.controller.security.AccountService;
import cloud.aether.controller.security.TlsIdentity;
import cloud.aether.protocol.Connection;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;

/** Spring composition of the controller. The domain services themselves do not depend on Spring. */
@SpringBootApplication(proxyBeanMethods = false)
public class ControllerApplication {
    /** Identity of this process: the configured or host name, unique per start. */
    public record ControllerId(String name, String instance) {
    }

    @Bean
    ControllerId controllerId(ControllerConfig config) {
        var name = config.id();
        if (name == null) {
            try {
                name = InetAddress.getLocalHost().getHostName();
            } catch (UnknownHostException e) {
                name = "controller";
            }
        }
        return new ControllerId(name, Ids.next("ctl"));
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean(destroyMethod = "close")
    Database database(ControllerConfig config) {
        return new Database(config.database()).migrate();
    }

    @Bean
    SecretBox secretBox(ControllerConfig config) throws IOException {
        return SecretBox.loadOrCreate(config.data().resolve("master.key"));
    }

    @Bean
    TlsIdentity tlsIdentity(ControllerConfig config) {
        return TlsIdentity.loadOrCreate(config.data().resolve("node-tls.p12"), config.nodes().keystorePassword());
    }

    @Bean(destroyMethod = "close")
    NodeServer nodeServer(TlsIdentity identity, Database database, ControllerId id) {
        return new NodeServer(identity, new RootRepository(database), id.name(), Connection.Options.DEFAULT);
    }

    @Bean(destroyMethod = "close")
    ControllerCore controllerCore(ControllerConfig config, Database database, NodeServer nodes, SecretBox secrets, TlsIdentity identity, ControllerId id, Clock clock) {
        var advertised = config.nodes().advertise() != null ? config.nodes().advertise() : id.name() + ":" + config.nodes().port();
        return new ControllerCore(database, nodes, new ControllerCore.Options(config.cluster(), config.security(), secrets, identity.fingerprint(), advertised,
            config.data()), clock);
    }

    @Bean
    AccountService accounts(ControllerCore core) {
        return core.accounts();
    }

    @Bean(destroyMethod = "close")
    LeaderElection leaderElection(Database database, ControllerId id) {
        return new LeaderElection(database, id.name());
    }

    @Bean
    JsonMapperBuilderCustomizer json() {
        return Json::configure;
    }
}
