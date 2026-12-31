package cloud.aether.cli;

import cloud.aether.api.model.Rollout;
import cloud.aether.api.model.TemplateRequest;
import cloud.aether.api.model.TemplateView;
import cloud.aether.api.model.TemplateView.TemplateScope;
import cloud.aether.api.model.TemplateView.TemplateStorage;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Command(name = "template", description = "Manage templates")
final class TemplateCommand {
    private final Cli cli;

    TemplateCommand(Cli cli) {
        this.cli = cli;
    }

    @Command(description = "List templates")
    public void list() {
        var templates = cli.await(cli.client().templates().list());
        cli.out.result(templates, () -> cli.out.table(List.of("NAME", "SCOPE", "PARENT", "STORAGE", "ACTIVE", "VERSIONS"), templates.stream().map(t ->
            Output.cells(t.name(), t.scope(), t.parent(), t.storage(), t.activeVersion(), t.versions().size())).toList()));
    }

    @Command(description = "Show a template and its versions")
    public void info(@Parameters(paramLabel = "NAME") String name) {
        var t = cli.await(cli.client().templates().get(name));
        cli.out.result(t, () -> {
            cli.out.details("Name", t.name(), "Description", t.description(), "Scope", t.scope(), "Parent", t.parent(), "Storage", t.storage(),
                "Active version", t.activeVersion(), "Exclusions", t.exclusions().isEmpty() ? null : Output.join(t.exclusions()));
            if (!t.versions().isEmpty()) {
                cli.out.line("");
                cli.out.table(List.of("VERSION", "FILES", "SIZE", "CREATED", "BY", "NOTE"), t.versions().stream().map(v -> Output.cells(v.version(), v.files(),
                    v.sizeBytes() / 1024 + " KiB", Output.time(v.createdAt()), v.createdBy(), v.note())).toList());
            }
        });
    }

    @Command(description = "Create a template, optionally with its first version")
    public void create(@Parameters(paramLabel = "NAME") String name,
                       @Option(names = "--scope", description = "${COMPLETION-CANDIDATES} (default: GROUP)") TemplateScope scope,
                       @Option(names = "--storage", description = "${COMPLETION-CANDIDATES} (default: CENTRAL)") TemplateStorage storage,
                       @Option(names = "--parent", description = "Template to build on") String parent,
                       @Option(names = "--description") String description,
                       @Option(names = "--variable", paramLabel = "NAME=VALUE", description = "Value that replaces the placeholder of this name in files; repeat it for several") Map<String, String> variables,
                       @Option(names = "--from", paramLabel = "PATH", description = "Directory or zip archive with the files") Path source) {
        cli.await(cli.client().templates().create(new TemplateRequest(name, scope, parent, storage, description, null, variables)));
        var result = source == null ? cli.await(cli.client().templates().get(name)) : upload(name, source, null);
        cli.out.result(result, () -> cli.out.success("Created template " + name));
    }

    @Command(description = "Upload a directory or zip archive as a new version")
    public void upload(@Parameters(index = "0", paramLabel = "NAME") String name, @Parameters(index = "1", paramLabel = "PATH") Path source,
                       @Option(names = "--note", description = "What has changed") String note,
                       @Option(names = "--deploy", description = "Also bring it to running servers") boolean deploy) {
        var template = upload(name, source, note);
        if (!deploy) {
            cli.out.result(template, () -> cli.out.success("Uploaded version " + template.versions().stream().mapToInt(TemplateView.Version::version).max().orElse(0)
                + " of " + name));
            return;
        }
        deploy(name, null, false, false);
    }

    private TemplateView upload(String name, Path source, String note) {
        Path temporary = null;
        try {
            var archive = source;
            if (Files.isDirectory(source)) {
                cli.out.progress("Packing " + source);
                temporary = Files.createTempFile("aether-template-", ".zip");
                pack(source, temporary);
                archive = temporary;
            } else if (!Files.isRegularFile(source)) {
                throw new CliException(CliException.USAGE, source + " does not exist");
            }
            cli.out.progress("Uploading " + Files.size(archive) / 1024 + " KiB");
            return cli.await(cli.client().templates().upload(name, archive, note));
        } catch (IOException e) {
            throw new CliException(CliException.FAILED, "Cannot read " + source + ": " + e.getMessage());
        } finally {
            cli.out.progress("");
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException e) {
                    cli.out.debug("Cannot delete " + temporary);
                }
            }
        }
    }

    static void pack(Path directory, Path target) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(target)); var files = Files.walk(directory)) {
            for (var file : (Iterable<Path>) files.sorted()::iterator) {
                // Links could point outside of the template, so they are skipped.
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    zip.putNextEntry(new ZipEntry(directory.relativize(file).toString().replace('\\', '/')));
                    Files.copy(file, zip);
                    zip.closeEntry();
                }
            }
        }
    }

    @Command(description = "Bring a version to running servers, one after the other")
    public int deploy(@Parameters(paramLabel = "NAME") String name,
                      @Option(names = "--version-number", paramLabel = "N", description = "Version to use (default: the active one)") Integer version,
                      @Option(names = "--no-rollback", description = "Do not return to the previous version when a server fails to start") boolean noRollback,
                      @Option(names = "--no-wait", description = "Return without waiting for the end") boolean noWait) {
        var rollout = cli.await(cli.client().templates().deploy(name, version, !noRollback));
        while (!noWait && rollout.status() == Rollout.Status.RUNNING) {
            cli.out.progress("Version " + rollout.version() + ": " + rollout.updated().size() + " of " + rollout.planned().size() + " servers");
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            rollout = cli.await(cli.client().templates().rollout(name));
        }
        cli.out.progress("");
        var last = rollout;
        cli.out.result(last, () -> {
            switch (last.status()) {
                case COMPLETED -> cli.out.success("Version " + last.version() + " runs on " + last.updated().size() + " servers");
                case RUNNING -> cli.out.note("The rollout of version " + last.version() + " continues");
                default -> cli.out.error("The rollout " + (last.status() == Rollout.Status.ROLLED_BACK ? "was rolled back" : "failed") + ": " + last.error());
            }
        });
        return last.status() == Rollout.Status.FAILED || last.status() == Rollout.Status.ROLLED_BACK ? CliException.FAILED : 0;
    }

    @Command(description = "Use a version for servers that start from now on")
    public void activate(@Parameters(index = "0", paramLabel = "NAME") String name, @Parameters(index = "1", paramLabel = "VERSION") int version) {
        var template = cli.await(cli.client().templates().activate(name, version));
        cli.out.result(template, () -> cli.out.success("Version " + version + " of " + name + " is active"));
    }

    @Command(description = "Download a version as a zip archive")
    public void download(@Parameters(index = "0", paramLabel = "NAME") String name, @Parameters(index = "1", paramLabel = "VERSION") int version,
                         @Parameters(index = "2", paramLabel = "FILE") Path target) {
        cli.await(cli.client().templates().download(name, version, target));
        cli.out.success("Saved " + target);
    }

    @Command(description = "Delete a template with all versions")
    public void delete(@Parameters(paramLabel = "NAME") String name) {
        cli.confirm("Delete template " + name + " with all versions?");
        cli.await(cli.client().templates().delete(name));
        cli.out.success("Deleted template " + name);
    }
}
