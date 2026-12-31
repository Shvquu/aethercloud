package cloud.aether.protocol.message;

import cloud.aether.api.model.ProxySpec;
import cloud.aether.api.model.RoutingSpec;
import cloud.aether.protocol.Messages.Name;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Synchronizes the set of reachable backend servers to proxies, as a full snapshot followed by deltas. */
public final class Backends {
    private Backends() {
    }

    /**
     * A running backend server as seen from the receiving root.
     *
     * @param host address that is reachable from the receiver: loopback, private or public
     * @param load CPU use in percent of the instance's limit
     */
    public record Backend(String instanceId, String name, String group, String host, int port, int players, int maxPlayers, double load,
                          boolean maintenance, String minecraftVersion) {
    }

    /**
     * Rules of a server group.
     *
     * @param kickAtMaintenance whether players have to leave when maintenance begins; false if the controller does not know this setting
     * @param messages          texts of the group that come before those of the proxy
     */
    public record GroupRoute(String group, RoutingSpec routing, boolean maintenance, boolean kickAtMaintenance, Map<String, String> messages) {
        public GroupRoute {
            messages = messages == null ? Map.of() : messages;
        }

        public GroupRoute(String group, RoutingSpec routing, boolean maintenance) {
            this(group, routing, maintenance, false, null);
        }
    }

    /** What the proxies of a group show and tell. Unlike the maintenance of an instance, this one does not include that it is about to stop. */
    public record ProxyGroup(String group, ProxySpec settings, boolean maintenance, boolean kickAtMaintenance, Map<String, String> messages) {
        public ProxyGroup {
            settings = settings == null ? ProxySpec.defaults() : settings;
            messages = messages == null ? Map.of() : messages;
        }
    }

    /** A running proxy with the public address that players can use. */
    public record Proxy(String instanceId, String name, String group, String host, int port) {
    }

    @Name("backends.snapshot")
    public record Snapshot(long revision, List<Backend> backends, List<GroupRoute> groups, List<Proxy> proxies,
                           List<ProxyGroup> proxyGroups) {
        public Snapshot {
            proxies = proxies == null ? List.of() : proxies;
            proxyGroups = proxyGroups == null ? List.of() : proxyGroups;
        }

        public Snapshot(long revision, List<Backend> backends, List<GroupRoute> groups, List<Proxy> proxies) {
            this(revision, backends, groups, proxies, null);
        }
    }

    /** Applies on top of {@code baseRevision}; groups, proxies and proxy groups are null without changes; a receiver at another revision asks for a snapshot with {@link Resync}. */
    @Name("backends.delta")
    public record Delta(long baseRevision, long revision, List<Backend> upserts, List<String> removals, List<GroupRoute> groups,
                        List<Proxy> proxies, List<ProxyGroup> proxyGroups) {
    }

    @Name("backends.resync")
    public record Resync() {
    }

    /** The receiving side of the synchronization. */
    public static final class View {
        private long revision = -1;
        private final Map<String, Backend> backends = new LinkedHashMap<>();
        private List<GroupRoute> groups = List.of();
        private List<Proxy> proxies = List.of();
        private List<ProxyGroup> proxyGroups = List.of();

        public synchronized void apply(Snapshot snapshot) {
            revision = snapshot.revision();
            backends.clear();
            snapshot.backends().forEach(b -> backends.put(b.instanceId(), b));
            groups = List.copyOf(snapshot.groups());
            proxies = List.copyOf(snapshot.proxies());
            proxyGroups = List.copyOf(snapshot.proxyGroups());
        }

        /** Returns false when the delta does not fit and a snapshot is needed. */
        public synchronized boolean apply(Delta delta) {
            if (delta.baseRevision() != revision) {
                return false;
            }
            revision = delta.revision();
            delta.removals().forEach(backends::remove);
            delta.upserts().forEach(b -> backends.put(b.instanceId(), b));
            if (delta.groups() != null) {
                groups = List.copyOf(delta.groups());
            }
            if (delta.proxies() != null) {
                proxies = List.copyOf(delta.proxies());
            }
            if (delta.proxyGroups() != null) {
                proxyGroups = List.copyOf(delta.proxyGroups());
            }
            return true;
        }

        public synchronized boolean isInitialized() {
            return revision >= 0;
        }

        public synchronized Snapshot snapshot() {
            return new Snapshot(revision, new ArrayList<>(backends.values()), groups, proxies, proxyGroups);
        }
    }

    /** Computes the delta between two snapshots, or null when nothing changed. */
    public static Delta diff(Snapshot from, Snapshot to) {
        var old = new LinkedHashMap<String, Backend>();
        from.backends().forEach(b -> old.put(b.instanceId(), b));
        var upserts = new ArrayList<Backend>();
        for (var backend : to.backends()) {
            if (!backend.equals(old.remove(backend.instanceId()))) {
                upserts.add(backend);
            }
        }
        boolean groupsChanged = !from.groups().equals(to.groups());
        boolean proxiesChanged = !from.proxies().equals(to.proxies());
        boolean proxyGroupsChanged = !from.proxyGroups().equals(to.proxyGroups());
        if (upserts.isEmpty() && old.isEmpty() && !groupsChanged && !proxiesChanged && !proxyGroupsChanged) {
            return null;
        }
        return new Delta(from.revision(), to.revision(), upserts, List.copyOf(old.keySet()), groupsChanged ? to.groups() : null,
            proxiesChanged ? to.proxies() : null, proxyGroupsChanged ? to.proxyGroups() : null);
    }
}
