package cloud.aether.cli;

import cloud.aether.api.model.InstanceView;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** A live overview in the terminal. */
final class Monitor {
    private static final int BUSIEST = 15;

    private final Cli cli;

    Monitor(Cli cli) {
        this.cli = cli;
    }

    void run(int seconds, boolean once) throws InterruptedException {
        while (true) {
            var client = cli.client();
            var statistics = client.system().statistics();
            var roots = client.roots().list();
            var servers = client.servers().list();
            var proxies = client.proxies().list();
            var alerts = client.monitoring().openAlerts();
            var total = cli.await(statistics);
            var instances = Stream.concat(cli.await(proxies).stream(), cli.await(servers).stream()).sorted(Comparator.comparingDouble(Monitor::load).reversed())
                .limit(BUSIEST).toList();
            var all = cli.await(roots);
            var open = cli.await(alerts);
            if (cli.out.json) {
                cli.out.result(java.util.Map.of("statistics", total, "roots", all, "busiest", instances, "alerts", open), () -> { });
            } else {
                if (!once) {
                    cli.out.raw("\u001b[H\u001b[2J");
                }
                cli.out.line(cli.out.style("AETHER", Output.Style.PURPLE) + "  " + total.players() + " players  " + total.serversRunning() + "/" + total.servers()
                    + " servers  " + total.proxiesRunning() + "/" + total.proxies() + " proxies  " + total.rootsOnline() + "/" + total.roots() + " roots  CPU "
                    + Output.percent(total.cpuPercent()) + "  RAM " + Output.memory(total.memoryUsedMb()) + "/" + Output.memory(total.memoryTotalMb()));
                cli.out.line("");
                if (!all.isEmpty()) {
                    cli.out.table(List.of("ROOT", "STATUS", "CPU", "MEMORY", "INSTANCES"), all.stream().map(r -> Output.cells(r.name(), cli.out.state(r.status()),
                        r.usage() == null ? "-" : Output.percent(r.usage().cpuPercent()),
                        r.usage() == null ? "-" : Output.memory(r.usage().memoryUsedMb()) + " / " + Output.memory(r.usage().memoryTotalMb()),
                        r.allocation().servers() + r.allocation().proxies())).toList());
                    cli.out.line("");
                }
                if (!instances.isEmpty()) {
                    InstanceCommands.table(cli.out, instances);
                }
                open.forEach(a -> cli.out.line("\n" + cli.out.state(a.severity()) + "  " + a.message()));
            }
            if (once) {
                return;
            }
            Thread.sleep(seconds * 1000L);
        }
    }

    private static double load(InstanceView instance) {
        return instance.stats() == null ? -1 : instance.stats().cpuPercent();
    }
}
