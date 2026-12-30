package cloud.aether.module;

import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceView;
import cloud.aether.api.model.PlayerView;
import cloud.aether.api.model.RootView;
import cloud.aether.api.model.SystemStatistics;

import java.util.List;

/** The network as modules see it. */
public interface Cloud {
    List<RootView> roots();

    List<GroupSpec> groups();

    /** Servers and proxies. */
    List<InstanceView> instances();

    List<PlayerView> players();

    SystemStatistics statistics();

    /** Creates and starts an instance of a group. */
    InstanceView create(String group);

    void start(String instance);

    void stop(String instance);

    void restart(String instance);

    void command(String instance, String line);
}
