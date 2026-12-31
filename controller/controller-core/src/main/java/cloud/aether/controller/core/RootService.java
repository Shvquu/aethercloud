package cloud.aether.controller.core;

import cloud.aether.api.model.Enrollment;
import cloud.aether.api.model.EventTypes;
import cloud.aether.api.model.NodeStatus;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RootLimits;
import cloud.aether.api.model.RootRequest;
import cloud.aether.api.model.RootState;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Ids;
import cloud.aether.controller.database.InstanceRepository;
import cloud.aether.controller.database.Root;
import cloud.aether.controller.database.RootRepository;
import cloud.aether.controller.security.NodeCredentials;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Registration and administration of root servers. */
public final class RootService {
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?|[0-9a-fA-F:.]{2,45}");

    private final RootRepository roots;
    private final InstanceRepository instances;
    private final ClusterView view;
    private final ClusterState state;
    private final InstanceService service;
    private final NodeGateway nodes;
    private final EventBus events;
    private final CoreConfig config;
    private final Clock clock;
    private final String tlsFingerprint;
    private final String advertisedAddress;

    /**
     * @param advertisedAddress host:port nodes use to reach this controller, shown in the enrollment command
     */
    public RootService(RootRepository roots, InstanceRepository instances, ClusterView view, ClusterState state, InstanceService service,
                       NodeGateway nodes, EventBus events, CoreConfig config, Clock clock, String tlsFingerprint, String advertisedAddress) {
        this.roots = roots;
        this.instances = instances;
        this.view = view;
        this.state = state;
        this.service = service;
        this.nodes = nodes;
        this.events = events;
        this.config = config;
        this.clock = clock;
        this.tlsFingerprint = tlsFingerprint;
        this.advertisedAddress = advertisedAddress;
    }

    public Enrollment register(RootRequest request) {
        Ids.requireName("Root name", request.name());
        if (roots.find(request.name()).isPresent()) {
            throw AetherException.conflict("Root '" + request.name() + "' already exists");
        }
        var blank = new Root(Ids.next("root"), request.name(), null, null, null, null, null, null, null, null, List.of(), List.of(), 0, RootState.ENABLED,
            RootLimits.defaults(), null, clock.instant(), new Root.Node(Ids.next("node"), null, null, 0, null, null));
        var root = merge(blank, request);
        root.groups().forEach(this::ensureGroup);
        roots.insert(root);
        changed(root);
        return enrollment(root);
    }

    /** Issues a new enrollment token, for example after a machine was reinstalled. The old key keeps working until it is used. */
    public Enrollment renewEnrollment(String idOrName) {
        return enrollment(view.requireRoot(idOrName));
    }

    private Enrollment enrollment(Root root) {
        var token = NodeCredentials.newEnrollmentToken(tlsFingerprint);
        var expires = clock.instant().plus(Duration.ofHours(config.enrollmentTokenHours()));
        roots.saveEnrollmentToken(root.node().id(), token.hash(), expires);
        return new Enrollment(root.id(), root.node().id(), token.token(), expires,
            "sudo aether-node enroll --controller " + advertisedAddress + " --token " + token.token());
    }

    public Root update(String idOrName, RootRequest request) {
        var current = view.requireRoot(idOrName);
        var updated = merge(current, request);
        if (!updated.name().equalsIgnoreCase(current.name()) && roots.find(updated.name()).isPresent()) {
            throw AetherException.conflict("Root '" + updated.name() + "' already exists");
        }
        updated.groups().forEach(this::ensureGroup);
        roots.update(updated);
        changed(updated);
        return view.requireRoot(current.id());
    }

    public Root setState(String idOrName, RootState newState) {
        return update(idOrName, new RootRequest(null, null, null, null, null, null, null, null, null, null, null, newState, null));
    }

    private static Root merge(Root root, RootRequest r) {
        var limits = r.limits() == null ? root.limits() : r.limits();
        var problems = new ArrayList<String>();
        limits.validate(problems::add);
        if (!problems.isEmpty()) {
            throw AetherException.invalid(String.join("; ", problems));
        }
        int priority = r.priority() == null ? root.priority() : r.priority();
        if (priority < -100 || priority > 100) {
            throw AetherException.invalid("priority must be between -100 and 100");
        }
        var groups = r.groups() == null ? root.groups() : r.groups();
        groups.forEach(g -> Ids.requireName("Root group name", g));
        return new Root(root.id(), r.name() == null ? root.name() : Ids.requireName("Root name", r.name()), text(r.description(), root.description()),
            root.hostname(), host(r.publicAddress(), root.publicAddress()), host(r.privateAddress(), root.privateAddress()),
            text(r.network(), root.network()), text(r.region(), root.region()),
            coordinate(r.latitude(), root.latitude(), 90), coordinate(r.longitude(), root.longitude(), 180), r.tags() == null ? root.tags() : r.tags(),
            groups.stream().distinct().toList(), priority, r.state() == null ? root.state() : r.state(), limits, root.hardware(), root.createdAt(), root.node());
    }

    /** An empty string clears an optional field, null keeps it. */
    private static String text(String requested, String current) {
        return requested == null ? current : requested.isBlank() ? null : requested.strip();
    }

    private static String host(String requested, String current) {
        var value = text(requested, current);
        if (value != null && !HOST.matcher(value).matches()) {
            throw AetherException.invalid("Not a host name or IP address: " + value);
        }
        return value;
    }

    private static Double coordinate(Double requested, Double current, int limit) {
        if (requested != null && !(Math.abs(requested) <= limit)) {
            throw AetherException.invalid("Coordinates are out of range");
        }
        return requested == null ? current : requested;
    }

    private void ensureGroup(String name) {
        if (roots.findGroups().stream().noneMatch(g -> g.name().equals(name))) {
            roots.saveGroup(name, null);
        }
    }

    /**
     * Removes a root. Without {@code force} it must not host instances; with it, their records are dropped and only make
     * sense for machines that are gone for good.
     */
    public void delete(String idOrName, boolean force) {
        var root = view.requireRoot(idOrName);
        var hosted = instances.findByRoot(root.id());
        if (!hosted.isEmpty() && !force) {
            throw AetherException.conflict("Root '" + root.name() + "' still hosts " + hosted.size() + " instances; drain it first");
        }
        if (!hosted.isEmpty() && state.status(root) == NodeStatus.ONLINE) {
            throw AetherException.conflict("Root '" + root.name() + "' is online; drain it instead of forcing the removal");
        }
        nodes.disconnect(root.node().id(), "root was removed");
        hosted.forEach(service::remove);
        roots.delete(root.id());
        state.forgetNode(root.node().id());
        events.publish(EventTypes.ROOT_CHANGED, Permissions.ROOTS_READ, java.util.Map.of("id", root.id(), "name", root.name(), "removed", true));
    }

    private void changed(Root root) {
        events.publish(EventTypes.ROOT_CHANGED, Permissions.ROOTS_READ, view.root(root.id()));
    }
}
