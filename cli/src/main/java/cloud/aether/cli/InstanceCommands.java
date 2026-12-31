package cloud.aether.cli;

import cloud.aether.api.model.CreateInstanceRequest;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.InstanceView;
import cloud.aether.sdk.Instances;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;

/** Commands that servers and proxies have in common. */
abstract class InstanceCommands {
    private static final Duration PATIENCE = Duration.ofMinutes(10);

    protected final Cli cli;
    private final String label;

    InstanceCommands(Cli cli, String label) {
        this.cli = cli;
        this.label = label;
    }

    protected abstract Instances api();

    @Command(description = "List with state, version, players and usage")
    public void list(@Option(names = "--group", description = "Only this group") String group,
                     @Option(names = "--root", description = "Only this root server") String root,
                     @Option(names = "--state", description = "Only this state: ${COMPLETION-CANDIDATES}") InstanceState state) {
        var all = cli.await(api().list(group, root, state));
        cli.out.result(all, () -> table(cli.out, all));
    }

    static void table(Output out, List<InstanceView> instances) {
        out.table(List.of("NAME", "GROUP", "NODE", "STATE", "VERSION", "PLAYERS", "RAM", "CPU"), instances.stream().map(i -> {
            var stats = i.stats();
            return Output.cells(i.name(), i.group(), i.rootName(), out.state(i.state()), i.minecraftVersion(),
                stats == null ? "-" : stats.players() + "/" + stats.maxPlayers(),
                stats == null ? "-" : Output.memory(stats.memoryMb()) + " / " + Output.memory(i.ramLimitMb()), stats == null ? "-" : Output.percent(stats.cpuPercent()));
        }).toList());
    }

    @Command(description = "Show everything about one")
    public void info(@Parameters(paramLabel = "NAME") String name) {
        var i = cli.await(api().get(name));
        var s = i.stats();
        cli.out.result(i, () -> cli.out.details("Name", i.name(), "Id", i.id(), "Group", i.group(), "State", cli.out.state(i.state()), "Problem", i.lastError(),
            "Software", i.software() + " " + i.minecraftVersion(), "Root", i.rootName(), "Address", i.address() == null ? null : i.address() + ":" + i.port(),
            "Persistent", i.persistent() ? "yes" : "no", "Maintenance", i.maintenance() ? "yes" : null,
            "Players", s == null ? null : s.players() + " of " + s.maxPlayers(),
            "Memory", s == null ? Output.memory(i.ramLimitMb()) + " limit" : Output.memory(s.memoryMb()) + " of " + Output.memory(i.ramLimitMb()),
            "CPU", s == null ? null : Output.percent(s.cpuPercent()) + " of " + i.cpuLimit() + " cores",
            "TPS", s == null || s.tps() == null ? null : String.format(Locale.ROOT, "%.1f", s.tps()),
            "Crashes", i.crashes() == 0 ? null : i.crashes(), "Started", i.startedAt() == null ? null : Output.time(i.startedAt()), "Created", Output.time(i.createdAt())));
    }

    @Command(description = "Create one or more in a group and start them")
    public int create(@Parameters(paramLabel = "GROUP") String group,
                      @Option(names = {"-n", "--count"}, defaultValue = "1", description = "How many (default: ${DEFAULT-VALUE})") int count,
                      @Option(names = "--root", description = "Root server to use instead of the best one") String root,
                      @Option(names = "--no-start", description = "Only create") boolean noStart,
                      @Option(names = "--no-wait", description = "Return without waiting until they run") boolean noWait) {
        var created = cli.await(api().create(new CreateInstanceRequest(group, root, count, !noStart)));
        return finish(created, "Created", noStart || noWait ? null : i -> i.state() == InstanceState.RUNNING);
    }

    @Command(description = "Start")
    public int start(@Parameters(arity = "1..*", paramLabel = "NAME") List<String> names,
                     @Option(names = "--no-wait", description = "Return without waiting until they run") boolean noWait) {
        return finish(each(names, n -> cli.await(api().start(n))), "Started", noWait ? null : i -> i.state() == InstanceState.RUNNING);
    }

    @Command(description = "Stop")
    public int stop(@Parameters(arity = "1..*", paramLabel = "NAME") List<String> names,
                    @Option(names = "--force", description = "End the process at once, without saving") boolean force,
                    @Option(names = "--no-wait", description = "Return without waiting until they have stopped") boolean noWait) {
        if (force) {
            cli.confirm("Unsaved progress on " + String.join(", ", names) + " is lost. Stop by force?");
        }
        return finish(each(names, n -> cli.await(api().stop(n, force))), "Stopped", noWait ? null : i -> i.state() == InstanceState.STOPPED);
    }

    @Command(description = "Restart")
    public int restart(@Parameters(arity = "1..*", paramLabel = "NAME") List<String> names,
                       @Option(names = "--no-wait", description = "Return without waiting until they run again") boolean noWait) {
        var before = new java.util.HashMap<String, java.time.Instant>();
        var restarted = each(names, n -> {
            var view = cli.await(api().get(n));
            before.put(view.id(), view.startedAt());
            return cli.await(api().restart(n));
        });
        return finish(restarted, "Restarted", noWait ? null
            : i -> i.state() == InstanceState.RUNNING && i.startedAt() != null && !i.startedAt().equals(before.get(i.id())));
    }

    @Command(description = "Delete, including all files; backups stay")
    public int delete(@Parameters(arity = "1..*", paramLabel = "NAME") List<String> names) {
        cli.confirm("Delete " + label + " " + String.join(", ", names) + " with all files?");
        return finish(each(names, n -> cli.await(api().delete(n))), "Deleted", null);
    }

    @Command(description = "Show the console")
    public void logs(@Parameters(paramLabel = "NAME") String name,
                     @Option(names = {"-n", "--lines"}, defaultValue = "100", description = "How many lines (default: ${DEFAULT-VALUE})") int lines,
                     @Option(names = {"-f", "--follow"}, description = "Keep printing new lines") boolean follow) throws InterruptedException {
        var log = cli.await(api().logs(name, lines));
        if (!follow) {
            cli.out.result(log, () -> log.lines().forEach(cli.out::line));
            return;
        }
        log.lines().forEach(cli.out::line);
        var failure = new String[1];
        var end = new CountDownLatch(1);
        var events = cli.client().events();
        events.onError(e -> {
            failure[0] = e.getMessage();
            end.countDown();
        });
        events.console(name, more -> more.forEach(cli.out::line));
        end.await();
        throw new CliException(CliException.FAILED, failure[0]);
    }

    @Command(description = "Send a command to the console")
    public void command(@Parameters(index = "0", paramLabel = "NAME") String name,
                        @Parameters(index = "1..*", arity = "1..*", paramLabel = "COMMAND") List<String> words) {
        cli.await(api().command(name, String.join(" ", words)));
        cli.out.success("Sent to " + name);
    }

    @Command(description = "Show usage over time")
    public void metrics(@Parameters(paramLabel = "NAME") String name,
                        @Option(names = "--range", defaultValue = "1h", description = "Such as 30m, 6h or 7d (default: ${DEFAULT-VALUE})") String range) {
        History.print(cli, cli.await(api().statistics(name, range)));
    }

    // ---- waiting -------------------------------------------------------------------------------------------------

    private interface Step {
        InstanceView apply(String name);
    }

    private static List<InstanceView> each(List<String> names, Step step) {
        var results = new ArrayList<InstanceView>();
        names.forEach(n -> results.add(step.apply(n)));
        return results;
    }

    /** Waits until every instance has reached its goal and reports the outcome. */
    private int finish(List<InstanceView> instances, String verb, Predicate<InstanceView> goal) {
        var results = new ArrayList<InstanceView>();
        int failed = 0;
        for (var instance : instances) {
            var last = goal == null ? instance : waitFor(instance, goal);
            results.add(last);
            if (goal == null || goal.test(last)) {
                cli.out.success(verb + " " + last.name() + (last.rootName() == null || goal == null ? "" : " on " + last.rootName()));
            } else {
                failed++;
                cli.out.error(last.name() + " is " + last.state() + (last.lastError() == null ? "" : ": " + last.lastError()));
            }
        }
        cli.out.result(results, () -> {
            if (cli.out.quiet) {
                results.forEach(i -> cli.out.line(i.name()));
            }
        });
        return failed == 0 ? 0 : CliException.FAILED;
    }

    private InstanceView waitFor(InstanceView instance, Predicate<InstanceView> goal) {
        long start = System.nanoTime();
        var current = instance;
        while (!goal.test(current) && System.nanoTime() - start < PATIENCE.toNanos()) {
            boolean settled = current.state() == InstanceState.CRASHED || current.state() == InstanceState.LOST;
            if (settled && System.nanoTime() - start > Duration.ofSeconds(1).toNanos()) {
                break;
            }
            cli.out.progress(current.name() + ": " + String.valueOf(current.state()).toLowerCase(Locale.ROOT)
                + (current.state() == InstanceState.PENDING && current.lastError() != null ? " (" + current.lastError() + ")" : "") + " "
                + Output.duration(Duration.ofNanos(System.nanoTime() - start)));
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            current = cli.await(api().get(instance.id()));
        }
        cli.out.progress("");
        return current;
    }
}
