package cloud.aether.controller.api;

import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.controller.core.ControllerCore;
import org.springframework.stereotype.Component;

/** Current values for Prometheus. History for the dashboard is stored in the database independently of this. */
@Component
class Metrics {
    private final ControllerCore core;

    Metrics(ControllerCore core) {
        this.core = core;
    }

    String render() {
        var out = new StringBuilder(8192);
        var total = core.view().statistics(core.players().count());
        gauge(out, "aether_players", "Players online", "", total.players());
        gauge(out, "aether_nodes_online", "Connected node agents", "", total.nodesOnline());
        gauge(out, "aether_alerts_open", "Open alerts", "", core.monitoring().openAlerts().size());
        header(out, "aether_root_up", "Whether the root's node agent is connected");
        var roots = core.view().roots();
        roots.forEach(r -> line(out, "aether_root_up", label("root", r.name()), r.usage() != null && r.status() == cloud.aether.api.model.NodeStatus.ONLINE ? 1 : 0));
        header(out, "aether_root_cpu_percent", "CPU usage of the root");
        roots.stream().filter(r -> r.usage() != null).forEach(r -> line(out, "aether_root_cpu_percent", label("root", r.name()), r.usage().cpuPercent()));
        header(out, "aether_root_memory_used_bytes", "Used memory of the root");
        roots.stream().filter(r -> r.usage() != null)
            .forEach(r -> line(out, "aether_root_memory_used_bytes", label("root", r.name()), r.usage().memoryUsedMb() * 1048576.0));
        header(out, "aether_root_memory_allocated_bytes", "Memory allocated to instances on the root");
        roots.forEach(r -> line(out, "aether_root_memory_allocated_bytes", label("root", r.name()), r.allocation().allocatedMemoryMb() * 1048576.0));
        var instances = java.util.stream.Stream.concat(core.view().instances(InstanceKind.SERVER).stream(), core.view().instances(InstanceKind.PROXY).stream()).toList();
        header(out, "aether_instances", "Instances by group and state");
        instances.stream().collect(java.util.stream.Collectors.groupingBy(i -> label("group", i.group()) + "," + label("state", i.state().name()),
            java.util.TreeMap::new, java.util.stream.Collectors.counting())).forEach((labels, count) -> line(out, "aether_instances", labels, count));
        var running = instances.stream().filter(i -> i.state() == InstanceState.RUNNING && i.stats() != null).toList();
        header(out, "aether_instance_players", "Players on the instance");
        running.forEach(i -> line(out, "aether_instance_players", labels(i), i.stats().players()));
        header(out, "aether_instance_cpu_percent", "CPU usage of the instance; 100 is one core");
        running.forEach(i -> line(out, "aether_instance_cpu_percent", labels(i), i.stats().cpuPercent()));
        header(out, "aether_instance_memory_bytes", "Resident memory of the instance");
        running.forEach(i -> line(out, "aether_instance_memory_bytes", labels(i), i.stats().memoryMb() * 1048576.0));
        header(out, "aether_instance_tps", "Ticks per second");
        running.stream().filter(i -> i.stats().tps() != null).forEach(i -> line(out, "aether_instance_tps", labels(i), i.stats().tps()));
        return out.toString();
    }

    private static String labels(cloud.aether.api.model.InstanceView instance) {
        return label("instance", instance.name()) + "," + label("group", instance.group()) + "," + label("root", String.valueOf(instance.rootName()));
    }

    private static String label(String name, String value) {
        return name + "=\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private static void header(StringBuilder out, String name, String help) {
        out.append("# HELP ").append(name).append(' ').append(help).append("\n# TYPE ").append(name).append(" gauge\n");
    }

    private static void line(StringBuilder out, String name, String labels, double value) {
        out.append(name);
        if (!labels.isEmpty()) {
            out.append('{').append(labels).append('}');
        }
        out.append(' ').append(value).append('\n');
    }

    private static void gauge(StringBuilder out, String name, String help, String labels, double value) {
        header(out, name, help);
        line(out, name, labels, value);
    }
}
