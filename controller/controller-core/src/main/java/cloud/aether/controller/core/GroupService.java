package cloud.aether.controller.core;

import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.GroupSpec;
import cloud.aether.api.model.InstanceKind;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.ScalingSpec;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import cloud.aether.controller.database.GroupRepository;
import cloud.aether.controller.database.Instance.Desired;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.TemplateRepository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

/** Definitions of server and proxy groups. */
public final class GroupService {
    private final GroupRepository groups;
    private final InstanceRepository instances;
    private final TemplateRepository templates;
    private final InstanceService service;
    private final EventBus events;
    /** Held from reading a definition to saving the changed one, so that no change is lost. */
    private final ReentrantLock changes = new ReentrantLock();

    public GroupService(GroupRepository groups, InstanceRepository instances, TemplateRepository templates, InstanceService service, EventBus events) {
        this.groups = groups;
        this.instances = instances;
        this.templates = templates;
        this.service = service;
        this.events = events;
    }

    public List<GroupSpec> list(InstanceKind kind) {
        return groups.findAll(kind);
    }

    /** A server group or proxy group; their names are unique together. */
    public GroupSpec find(String name) {
        return groups.find(name).orElseThrow(() -> AetherException.notFound("Group", name));
    }

    public GroupSpec get(InstanceKind kind, String name) {
        return groups.find(name).filter(g -> g.kind() == kind)
            .orElseThrow(() -> AetherException.notFound(kind == InstanceKind.PROXY ? "Proxy group" : "Group", name));
    }

    public GroupSpec create(InstanceKind kind, GroupSpec spec) {
        check(kind, spec);
        if (groups.find(spec.name()).isPresent()) {
            throw AetherException.conflict("Group '" + spec.name() + "' already exists");
        }
        groups.insert(spec);
        changed(spec.name());
        return spec;
    }

    public GroupSpec update(InstanceKind kind, String name, GroupSpec spec) {
        return update(kind, name, spec, false);
    }

    /**
     * Replaces the definition. Running instances keep their settings until they restart; routing, maintenance, messages and
     * what proxies show apply at once. Instances of a
     * group that becomes persistent keep the files they have now.
     *
     * @param setFilesAside confirms that the instances of a group that is no longer persistent start with fresh files from their next start
     */
    public GroupSpec update(InstanceKind kind, String name, GroupSpec spec, boolean setFilesAside) {
        return change(kind, name, current -> spec, setFilesAside);
    }

    /** @param held what the caller may do, because nobody can give plugins more than that */
    public GroupSpec update(InstanceKind kind, String name, GroupSpec spec, Collection<String> held, boolean setFilesAside) {
        return change(kind, name, current -> {
            checkGrants(current, spec, held);
            return spec;
        }, setFilesAside);
    }

    /**
     * Changes some settings and leaves the others as they are.
     *
     * @param patch JSON Merge Patch for the definition: fields to change, with null for those that return to their default
     * @param held  what the caller may do, because nobody can give plugins more than that
     */
    public GroupSpec patch(InstanceKind kind, String name, ObjectNode patch, Collection<String> held, boolean setFilesAside) {
        return change(kind, name, current -> {
            GroupSpec spec;
            try {
                spec = Json.mapper().treeToValue(Json.patch(Json.mapper().valueToTree(current), patch), GroupSpec.class);
            } catch (JacksonException e) {
                throw AetherException.invalid("Invalid change of a group: " + e.getOriginalMessage());
            }
            checkGrants(current, spec, held);
            return spec;
        }, setFilesAside);
    }

    /**
     * Refuses a definition that gives plugins permissions its author does not have.
     *
     * @param current the definition before the change, or null for a new group. What it grants already can stay
     */
    public static void checkGrants(GroupSpec current, GroupSpec spec, Collection<String> held) {
        var known = current == null ? Permissions.PLUGIN_DEFAULT : current.pluginPermissions();
        for (var permission : spec.pluginPermissions()) {
            if (!Permissions.grants(known, permission) && !Permissions.grants(held, permission)) {
                throw new AetherException(ErrorCode.FORBIDDEN, "Permission '" + permission + "' is required to give it to the plugins of a group");
            }
        }
    }

    private GroupSpec change(InstanceKind kind, String name, UnaryOperator<GroupSpec> change, boolean setFilesAside) {
        changes.lock();
        try {
            var current = get(kind, name);
            return replace(kind, name, current, change.apply(current), setFilesAside);
        } finally {
            changes.unlock();
        }
    }

    private GroupSpec replace(InstanceKind kind, String name, GroupSpec current, GroupSpec spec, boolean setFilesAside) {
        if (!current.name().equals(spec.name())) {
            throw AetherException.invalid("A group cannot be renamed");
        }
        check(kind, spec);
        if (current.persistent() && !spec.persistent() && !setFilesAside) {
            long affected = instances.findByGroup(current.name()).stream().filter(i -> i.persistent() && i.rootId() != null).count();
            if (affected > 0) {
                throw AetherException.conflict("'" + name + "' would no longer be persistent, and " + affected + " of its instances may have files. At "
                    + "their next start those are moved to 'discarded' on their root, and the instances begin with fresh ones. Confirm this with "
                    + "setFilesAside=true (aether group apply --set-files-aside), or keep persistent: true");
            }
        }
        if (!current.persistent() && spec.persistent()) {
            // Before the change is saved: once it is, nobody expects a stop to delete these files.
            service.keepFiles(instances.findByGroup(current.name()));
        }
        groups.update(spec);
        changed(spec.name());
        service.reconcileSoon();
        if (current.maintenance() != spec.maintenance() || !current.variables().equals(spec.variables())) {
            instances.findByGroup(spec.name()).stream().filter(i -> i.state().isActive()).forEach(service::pushMetadata);
        }
        return spec;
    }

    public GroupSpec setMaintenance(InstanceKind kind, String name, boolean maintenance) {
        return change(kind, name, current -> current.withMaintenance(maintenance), false);
    }

    /**
     * @param count fixed number of instances, or null to return to automatic scaling
     */
    public GroupSpec setManualCount(InstanceKind kind, String name, Integer count) {
        return change(kind, name, group -> {
            if (count != null && count > group.maxServers()) {
                throw AetherException.invalid("The group allows at most " + group.maxServers() + " instances");
            }
            return group.withScaling(group.scaling().withManualCount(count));
        }, false);
    }

    private void check(InstanceKind kind, GroupSpec spec) {
        var problems = new ArrayList<String>();
        if (spec.type().isProxy() != (kind == InstanceKind.PROXY)) {
            problems.add(kind == InstanceKind.PROXY ? "type must be VELOCITY for proxy groups" : "type must be PAPER, PURPUR or CUSTOM for server groups");
        }
        spec.validate(problems::add);
        for (var template : spec.templates()) {
            if (templates.find(template).isEmpty()) {
                problems.add("template '" + template + "' does not exist");
            }
        }
        if (!problems.isEmpty()) {
            throw AetherException.invalid("Invalid group: " + String.join("; ", problems));
        }
    }

    /**
     * @param force also delete the group's instances, including the data of persistent ones
     */
    public void delete(InstanceKind kind, String name, boolean force) {
        var group = get(kind, name);
        var members = instances.findByGroup(group.name());
        if (!members.isEmpty()) {
            if (!force) {
                throw AetherException.conflict("Group '" + name + "' still has " + members.size() + " instances");
            }
            // Nothing may recreate the instances while they are being removed.
            groups.update(group.edit().instances(0, group.maxServers()).scaling(ScalingSpec.defaults()).autoStart(false).maintenance(true).build());
            removeInstances(group);
        }
        groups.delete(group.name());
        changed(group.name());
    }

    private void removeInstances(GroupSpec group) {
        long deadline = System.nanoTime() + Duration.ofSeconds(group.stopTimeoutSeconds() + 30L).toNanos();
        while (true) {
            var remaining = instances.findByGroup(group.name());
            if (remaining.isEmpty()) {
                return;
            }
            // Looked up again each time: a pass that had read the group before the update above may still have created some.
            remaining.forEach(i -> service.mutate(i.id(), current -> current.withDesired(Desired.DELETED)));
            if (System.nanoTime() > deadline) {
                throw AetherException.conflict("The instances of '" + group.name() + "' are still being removed; delete the group again in a moment");
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw AetherException.conflict("Interrupted while removing instances");
            }
        }
    }

    private void changed(String name) {
        events.publish(EventTypes.CONFIGURATION_CHANGED, Permissions.GROUPS_READ, Map.of("kind", "group", "name", name));
    }
}
