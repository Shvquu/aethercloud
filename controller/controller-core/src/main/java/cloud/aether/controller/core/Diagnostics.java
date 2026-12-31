package cloud.aether.controller.core;

import cloud.aether.api.model.AlertView.Severity;
import cloud.aether.api.model.Finding;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.InstanceState;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.RootState;
import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.controller.database.Database;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.InstanceRepository;

import java.util.ArrayList;
import java.util.List;

/** Examines the whole installation on demand and explains what is wrong and what to do about it. */
public final class Diagnostics {
    private final Database database;
    private final GroupRepository groups;
    private final InstanceRepository instances;
    private final TemplateService templates;
    private final ClusterView view;
    private final ClusterState state;
    private final Settings settings;

    public Diagnostics(Database database, GroupRepository groups, InstanceRepository instances, TemplateService templates, ClusterView view,
                       ClusterState state, Settings settings) {
        this.database = database;
        this.groups = groups;
        this.instances = instances;
        this.templates = templates;
        this.view = view;
        this.state = state;
        this.settings = settings;
    }

    public List<Finding> run() {
        var findings = new ArrayList<Finding>();
        if (!database.isHealthy()) {
            findings.add(new Finding(Severity.CRITICAL, "database", "PostgreSQL", "The database does not answer", "Check the PostgreSQL service and database.url"));
            return findings;
        }
        checkRoots(findings);
        checkGroups(findings);
        checkInstances(findings);
        findings.sort(java.util.Comparator.comparing(Finding::severity).reversed());
        return findings;
    }

    private void checkRoots(List<Finding> findings) {
        var candidates = view.candidates();
        if (candidates.isEmpty()) {
            findings.add(new Finding(Severity.WARNING, "roots", "network", "No root server is registered", "Register one with 'aether root register'"));
        }
        for (var c : candidates) {
            var root = c.root();
            var name = root.name();
            switch (c.status()) {
                case UNREACHABLE -> findings.add(new Finding(Severity.CRITICAL, "connectivity", name, "The node agent is unreachable",
                    "Check the machine, 'systemctl status aether-node' and that it can reach the controller's node port"));
                case DEGRADED -> findings.add(new Finding(Severity.WARNING, "connectivity", name, "Heartbeats are late or the agent is reconnecting",
                    "Check the network path between node and controller"));
                case AWAITING_ENROLLMENT -> findings.add(new Finding(Severity.INFO, "connectivity", name, "The node agent has never connected",
                    "Run the enrollment command on the machine"));
                case ONLINE -> {
                    if (!AetherVersion.current().equals(root.node().agentVersion())) {
                        findings.add(new Finding(Severity.INFO, "version", name, "Agent version " + root.node().agentVersion() + " differs from the controller's "
                            + AetherVersion.current(), "Upgrade the node agent"));
                    }
                }
            }
            if (c.status() == NodeStatus.ONLINE && c.allocatedMemoryMb() > c.allocatableMemoryMb()) {
                findings.add(new Finding(Severity.WARNING, "resources", name, "More memory is allocated than the limits allow",
                    "Move instances away or raise the limits of the root"));
            }
            var usage = c.usage();
            if (usage != null && usage.diskUsedMb() > usage.diskTotalMb() * 0.9) {
                findings.add(new Finding(Severity.WARNING, "resources", name, "Less than 10% disk space is left", "Delete old data or enlarge the disk"));
            }
            if (candidates.size() > 1 && root.publicAddress() == null && root.privateAddress() == null) {
                findings.add(new Finding(Severity.WARNING, "network", name, "No address is configured, so proxies on other roots cannot reach its servers",
                    "Set a public address, or a private address and network name"));
            }
        }
    }

    private void checkGroups(List<Finding> findings) {
        var specs = groups.findAll();
        if (specs.stream().anyMatch(g -> g.kind() == InstanceKind.SERVER) && !settings.network().eulaAccepted()) {
            findings.add(new Finding(Severity.CRITICAL, "configuration", "settings", "The Minecraft EULA is not accepted, so no server can start",
                "Read https://aka.ms/MinecraftEULA and accept it with 'aether settings --accept-eula' or in the system settings"));
        }
        var servers = specs.stream().filter(g -> g.kind() == InstanceKind.SERVER).toList();
        if (specs.stream().anyMatch(g -> g.kind() == InstanceKind.PROXY) && !servers.isEmpty() && servers.stream().noneMatch(g -> g.routing().initial())) {
            findings.add(new Finding(Severity.WARNING, "configuration", "routing", "No server group accepts joining players",
                "Set routing.initial on your lobby group"));
        }
        for (var group : specs) {
            try {
                templates.resolve(group, "");
            } catch (AetherException e) {
                findings.add(new Finding(Severity.CRITICAL, "template", group.name(), e.getMessage(), "Fix the template or remove it from the group"));
            }
            for (var fallback : group.routing().fallbackGroups()) {
                if (specs.stream().noneMatch(g -> g.name().equals(fallback))) {
                    findings.add(new Finding(Severity.WARNING, "configuration", group.name(), "Fallback group '" + fallback + "' does not exist",
                        "Correct routing.fallback-groups"));
                }
            }
            checkPlacement(findings, group);
        }
    }

    private void checkPlacement(List<Finding> findings, GroupSpec group) {
        var needs = new Scheduler.Needs(group.resources().ramLimit(), group.resources().cpuLimit(), group.resources().diskMb());
        // Ignores the current load: this finds groups that could not start even on an empty network.
        var empty = view.candidates().stream().filter(c -> c.root().hardware() != null && c.root().state() == RootState.ENABLED)
            .map(c -> new Scheduler.Candidate(c.root(), NodeStatus.ONLINE, null, List.of())).toList();
        if (!empty.isEmpty()) {
            var decision = new Scheduler().place(group, needs, empty, null);
            if (decision.root() == null) {
                findings.add(new Finding(Severity.WARNING, "placement", group.name(), decision.explain(), "Relax the group's placement or resources"));
            }
        }
    }

    private void checkInstances(List<Finding> findings) {
        for (var i : instances.findAll()) {
            if (i.isWanted() && i.state() == InstanceState.CRASHED) {
                findings.add(new Finding(Severity.CRITICAL, "startup", i.name(), String.valueOf(i.lastError()), "Read its crash report and console log"));
            } else if (i.isWanted() && i.state() == InstanceState.PENDING && i.lastError() != null) {
                findings.add(new Finding(Severity.WARNING, "startup", i.name(), i.lastError(), "Free capacity or change the group"));
            } else if (i.state() == InstanceState.RUNNING && i.kind() == InstanceKind.PROXY && state.stats(i.id()).map(s -> s.heapMaxMb() == 0).orElse(true)) {
                findings.add(new Finding(Severity.WARNING, "proxy", i.name(), "The proxy runs but its AETHER plugin sends no status",
                    "Check that no template removes plugins/aether-proxy.jar and read the proxy's log"));
            }
        }
    }
}
