package cloud.aether.cli;

import cloud.aether.api.model.BackupView;
import cloud.aether.api.model.RestoreBackupRequest;
import cloud.aether.sdk.AetherApiException;
import cloud.aether.sdk.Instances;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Command(name = "backup", description = "Manage backups of persistent servers and proxies")
final class BackupCommand {
    private static final Duration PATIENCE = Duration.ofHours(6);

    private final Cli cli;

    BackupCommand(Cli cli) {
        this.cli = cli;
    }

    @Command(description = "List backups, newest first")
    public void list(@Option(names = "--server", paramLabel = "NAME", description = "Only backups of this server or proxy") String server) {
        var all = cli.await(cli.client().backups().list()).stream()
            .filter(b -> server == null || b.instanceName().equalsIgnoreCase(server) || b.instanceId().equals(server)).toList();
        cli.out.result(all, () -> cli.out.table(List.of("ID", "SERVER", "CREATED", "STATE", "REASON", "VERSION", "SIZE", "NODE", "NOTE"), all.stream().map(b ->
            Output.cells(b.id(), b.instanceName(), Output.time(b.createdAt()), cli.out.state(b.state()), reason(b), b.version(),
                b.sizeBytes() == 0 ? "-" : size(b.sizeBytes()), b.rootName(), b.error() != null ? b.error() : b.note())).toList()));
    }

    @Command(description = "Show everything about one backup")
    public void info(@Parameters(paramLabel = "ID") String id) {
        var b = cli.await(cli.client().backups().get(id));
        cli.out.result(b, () -> cli.out.details("Id", b.id(), "State", cli.out.state(b.state()), "Problem", b.error(), "Server", b.instanceName(), "Group", b.group(),
            "Version", b.version(), "Root", b.rootName(), "Reason", reason(b), "Note", b.note(), "Archive", size(b.sizeBytes()),
            "Content", b.files() + " files, " + size(b.dataBytes()), "Warnings", b.warnings().isEmpty() ? null : String.join("; ", b.warnings()),
            "Created", Output.time(b.createdAt()), "Restored", b.restoredAt() == null ? null : Output.time(b.restoredAt())));
    }

    @Command(description = "Back up servers or proxies; they keep running")
    public int create(@Parameters(arity = "1..*", paramLabel = "NAME") List<String> names,
                      @Option(names = "--note", description = "Why, for the list") String note,
                      @Option(names = "--no-wait", description = "Return without waiting until the backups are finished") boolean noWait) {
        var started = new ArrayList<BackupView>();
        for (var name : names) {
            started.add(cli.await(find(name).backup(name, note)));
        }
        return finish(started, noWait, "Backed up", "Backing up");
    }

    @Command(description = "Replace the files of a stopped server with those of a backup")
    public int restore(@Parameters(paramLabel = "ID") String id,
                       @Option(names = "--to", paramLabel = "NAME", description = "Another persistent server, for example when the original was deleted") String target,
                       @Option(names = "--discard-current", description = "Do not back up the current files first") boolean discard,
                       @Option(names = "--no-wait", description = "Return without waiting until the files are in place") boolean noWait) {
        var backup = cli.await(cli.client().backups().get(id));
        cli.confirm("Replace all files of " + (target == null ? backup.instanceName() : target) + " with the backup from " + Output.time(backup.createdAt()) + "?"
            + (discard ? " The current files are lost." : ""));
        var started = cli.await(cli.client().backups().restore(id, new RestoreBackupRequest(target, !discard)));
        return finish(List.of(started), noWait, "Restored", "Restoring");
    }

    @Command(description = "Delete backups")
    public void delete(@Parameters(arity = "1..*", paramLabel = "ID") List<String> ids) {
        cli.confirm("Delete " + (ids.size() == 1 ? "backup " + ids.getFirst() : ids.size() + " backups") + "? This cannot be undone.");
        for (var id : ids) {
            cli.await(cli.client().backups().delete(id));
            cli.out.success("Deleted backup " + id);
        }
    }

    /** Names are unique among servers and proxies together. */
    private Instances find(String name) {
        try {
            cli.client().servers().get(name).join();
            return cli.client().servers();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof AetherApiException failure && failure.status() == 404) {
                return cli.client().proxies();
            }
            cli.await(cli.client().servers().get(name)); // Reports the problem.
            return cli.client().servers();
        }
    }

    private int finish(List<BackupView> started, boolean noWait, String done, String doing) {
        var results = new ArrayList<BackupView>();
        int failed = 0;
        for (var backup : started) {
            var last = noWait ? backup : waitFor(backup, doing);
            results.add(last);
            if (noWait) {
                cli.out.success(doing + " " + last.instanceName() + " (" + last.id() + ")");
            } else if (last.state() == BackupView.State.READY && last.error() == null) {
                cli.out.success(done + " " + last.instanceName() + " (" + last.id() + ", " + size(last.sizeBytes()) + ")");
                last.warnings().forEach(cli.out::warn);
            } else {
                failed++;
                cli.out.error(last.instanceName() + ": " + (last.error() == null ? "still " + last.state().name().toLowerCase(Locale.ROOT) : last.error()));
            }
        }
        cli.out.result(results, () -> {
            if (cli.out.quiet) {
                results.forEach(b -> cli.out.line(b.id()));
            }
        });
        return failed == 0 ? 0 : CliException.FAILED;
    }

    private BackupView waitFor(BackupView backup, String doing) {
        long start = System.nanoTime();
        var current = backup;
        while ((current.state() == BackupView.State.RUNNING || current.state() == BackupView.State.RESTORING) && System.nanoTime() - start < PATIENCE.toNanos()) {
            cli.out.progress(doing + " " + current.instanceName() + " " + Output.duration(Duration.ofNanos(System.nanoTime() - start)));
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            current = cli.await(cli.client().backups().get(backup.id()));
        }
        cli.out.progress("");
        return current;
    }

    private static String reason(BackupView backup) {
        return switch (backup.reason()) {
            case MANUAL -> "manual";
            case SCHEDULED -> "scheduled";
            case BEFORE_RESTORE -> "before restore";
        };
    }

    private static String size(long bytes) {
        return bytes < 1024 * 1024 ? Math.ceilDiv(bytes, 1024) + " KiB" : Output.memory(bytes / (1024 * 1024));
    }
}
