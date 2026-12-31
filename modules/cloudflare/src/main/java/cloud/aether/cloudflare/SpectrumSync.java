package cloud.aether.cloudflare;

import cloud.aether.api.model.AlertView;
import cloud.aether.cloudflare.Change.Action;
import cloud.aether.cloudflare.Status.State;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import cloud.aether.module.Documents;
import cloud.aether.module.ModuleContext;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/** Keeps the origins of Spectrum applications in step with the proxies. Independent of the DNS policies. */
final class SpectrumSync {
    private static final String READ = "modules.cloudflare.read";
    private static final Duration FIRST_RETRY = Duration.ofSeconds(15);
    private static final Duration LAST_RETRY = Duration.ofMinutes(10);

    /** @param origins what Cloudflare forwards players to, as {@code address:port} */
    record View(SpectrumPolicy policy, State state, String message, List<String> notes, List<String> origins, Instant syncedAt) {
    }

    private static final class Live {
        List<String> origins = List.of();
        /** What the application should forward to; compared to find out whether Cloudflare has to be called. */
        List<String> wanted;
        State state = State.UNKNOWN;
        String message = "Not compared with Cloudflare yet";
        List<String> notes = List.of();
        Instant syncedAt;
        int failures;
        Instant retryAt = Instant.MIN;
        Instant nextFullSync = Instant.MIN;
        Boolean alerting;
    }

    private final ModuleContext context;
    private final Settings settings;
    private final Accounts accounts;
    private final CloudflareApi api;
    private final Prober prober;
    private final ChangeLog log;
    private final Documents documents;
    private final Map<String, Live> live = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();

    SpectrumSync(ModuleContext context, Settings settings, Accounts accounts, CloudflareApi api, Prober prober, ChangeLog log) {
        this.context = context;
        this.settings = settings;
        this.accounts = accounts;
        this.api = api;
        this.prober = prober;
        this.log = log;
        this.documents = context.documents("spectrum");
    }

    private List<SpectrumPolicy> policies() {
        return documents.all().values().stream().map(d -> Json.mapper().treeToValue(d, SpectrumPolicy.class)).sorted(Comparator.comparing(SpectrumPolicy::name)).toList();
    }

    private SpectrumPolicy require(String id) {
        return policies().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow(() -> AetherException.notFound("Spectrum application", id));
    }

    List<View> views() {
        return policies().stream().map(this::view).toList();
    }

    private View view(SpectrumPolicy policy) {
        var state = live.getOrDefault(policy.id(), new Live());
        var shown = policy.removing() ? State.REMOVING : !policy.enabled() ? State.PAUSED : state.state;
        return new View(policy, shown, shown == State.PAUSED ? "The application stays as it is and is not looked after" : state.message, state.notes,
            state.origins, state.syncedAt);
    }

    boolean uses(String account) {
        return policies().stream().anyMatch(p -> p.account().equals(account));
    }

    View create(SpectrumPolicy draft, String actor) {
        return locked(() -> {
            var policy = check(draft).with(Keys.random(), null, false, Instant.now());
            documents.save(policy.id(), policy);
            return apply(policy, actor);
        });
    }

    View change(String id, SpectrumPolicy draft, String actor) {
        return locked(() -> {
            var current = require(id);
            var policy = check(draft.with(id, current.appId(), false, current.createdAt()));
            if (!policy.zoneId().equals(current.zoneId())) {
                throw AetherException.invalid("An application can't move to another zone. Create a new one there and delete this one");
            }
            documents.save(id, policy);
            return apply(policy, actor);
        });
    }

    private SpectrumPolicy check(SpectrumPolicy draft) {
        var zone = draft.account() == null || draft.account().isBlank() ? accounts.findZone(draft.zone())
            : accounts.zone(draft.account(), draft.zoneId() == null ? draft.zone() : draft.zoneId());
        var policy = draft.validated(zone, settings.allowPrivateAddresses());
        if (policies().stream().anyMatch(p -> !p.id().equals(policy.id()) && p.name().equals(policy.name()) && p.port().equals(policy.port()))) {
            throw AetherException.conflict("There is already an application for " + policy.name() + ":" + policy.port());
        }
        return policy;
    }

    private View apply(SpectrumPolicy policy, String actor) {
        if (policy.enabled() || policy.removing()) {
            sync(policy, actor);
        } else {
            live.remove(policy.id());
        }
        return policies().stream().filter(p -> p.id().equals(policy.id())).findFirst().map(this::view).orElse(null);
    }

    void delete(String id, String actor) {
        locked(() -> {
            var policy = require(id);
            if (settings.dryRun() && policy.appId() != null) {
                throw AetherException.conflict("The module is in dry-run mode, so the application can't be removed. Turn dry-run off first");
            }
            var removing = policy.with(id, policy.appId(), true, policy.createdAt());
            documents.save(id, removing);
            return apply(removing, actor);
        });
    }

    /** Runs every few seconds and calls Cloudflare when the origins changed or a full comparison is due. */
    void tick() {
        locked(() -> {
            for (var policy : policies()) {
                var state = live.computeIfAbsent(policy.id(), id -> new Live());
                var now = Instant.now();
                boolean due = state.failures > 0 || policy.removing() || !now.isBefore(state.nextFullSync)
                    || !origins(policy, new ArrayList<>()).equals(state.wanted);
                if ((policy.enabled() || policy.removing()) && due && !now.isBefore(state.retryAt)) {
                    sync(policy, ChangeLog.AUTOMATIC);
                }
            }
            return null;
        });
    }

    /** Healthy origins in a fixed order, so that a different order alone is no change. */
    private List<String> origins(SpectrumPolicy policy, List<String> notes) {
        return candidates(policy, notes).stream().filter(origin -> {
            boolean healthy = !policy.probe() || prober.isHealthy(origin);
            if (!healthy) {
                notes.add(origin + " does not accept connections");
            }
            return healthy;
        }).map(Endpoint::toString).distinct().sorted().toList();
    }

    private List<Endpoint> candidates(SpectrumPolicy policy, List<String> notes) {
        if (policy.proxyGroup() == null) {
            return policy.origins().stream().map(Endpoint::parse).toList();
        }
        var result = new ArrayList<Endpoint>();
        try {
            for (var proxy : context.cloud().proxies(policy.proxyGroup())) {
                var address = Addresses.parse(proxy.address());
                if (address == null || !settings.allowPrivateAddresses() && Addresses.isPrivate(address)) {
                    notes.add(proxy.name() + " is left out: its root " + proxy.root() + " has no public IP address");
                } else {
                    result.add(new Endpoint(Addresses.canonical(address), proxy.port()));
                }
            }
        } catch (AetherException e) {
            notes.add(e.getMessage());
        }
        return result;
    }

    Collection<Endpoint> probed() {
        var result = new HashSet<Endpoint>();
        policies().stream().filter(p -> p.enabled() && !p.removing() && p.probe()).forEach(p -> result.addAll(candidates(p, new ArrayList<>())));
        return result;
    }

    private void sync(SpectrumPolicy policy, String actor) {
        var state = live.computeIfAbsent(policy.id(), id -> new Live());
        try {
            var token = accounts.token(policy.account());
            var apps = api.spectrumApps(token, policy.zoneId());
            var existing = apps.stream().filter(a -> a.path("id").asString("").equals(policy.appId())).findFirst().orElse(null);
            if (policy.removing()) {
                remove(policy, token, existing, actor);
                return;
            }
            state.nextFullSync = Instant.now().plusSeconds(settings.syncIntervalSeconds());
            var notes = new ArrayList<String>();
            var origins = origins(policy, notes);
            state.notes = List.copyOf(notes);
            state.wanted = origins;
            var protocol = "tcp/" + policy.port();
            if (existing == null && apps.stream().anyMatch(a -> a.path("dns").path("name").asString("").equalsIgnoreCase(policy.name()) && a.path("protocol").asString("").equals(protocol))) {
                finish(policy, state, State.CONFLICT, "There is already a Spectrum application for " + policy.name() + " that AETHER did not create", List.of());
            } else if (origins.isEmpty()) {
                // Spectrum needs at least one origin, and an application without a living one is no worse than none.
                finish(policy, state, State.HOLDING, existing == null ? "Waiting for a healthy origin" : "No healthy origin; the last ones stay in place", current(existing));
            } else if (existing != null && matches(existing, policy, protocol, origins)) {
                finish(policy, state, State.SYNCED, null, origins);
            } else if (settings.dryRun()) {
                finish(policy, state, State.PENDING, "Dry-run mode holds back " + (existing == null ? "the creation of the application" : "new origins: " + String.join(", ", origins)), current(existing));
            } else {
                write(policy, token, existing, protocol, origins, actor);
                finish(policy, state, State.SYNCED, null, origins);
            }
        } catch (AetherException e) {
            state.failures++;
            var pause = FIRST_RETRY.multipliedBy(1L << Math.min(10, state.failures - 1));
            state.retryAt = Instant.now().plus(pause.compareTo(LAST_RETRY) > 0 ? LAST_RETRY : pause);
            show(policy, state, State.ERROR, e.getMessage());
        }
    }

    private void write(SpectrumPolicy policy, String token, JsonNode existing, String protocol, List<String> origins, String actor) {
        var body = body(policy, protocol, origins);
        var action = existing == null ? Action.CREATE : Action.UPDATE;
        var before = existing == null ? null : String.join(", ", current(existing));
        try {
            if (existing == null) {
                var created = api.createSpectrumApp(token, policy.zoneId(), body);
                documents.save(policy.id(), policy.with(policy.id(), created.path("id").asString(""), false, policy.createdAt()));
            } else {
                api.updateSpectrumApp(token, policy.zoneId(), policy.appId(), body);
            }
        } catch (AetherException e) {
            log(policy, actor, action, before, String.join(", ", origins), "The origins changed", e);
            throw e;
        }
        log(policy, actor, action, before, String.join(", ", origins), existing == null ? "The application is missing" : "The application differs from the policy", null);
    }

    private void remove(SpectrumPolicy policy, String token, JsonNode existing, String actor) {
        if (existing != null) {
            var before = String.join(", ", current(existing));
            try {
                api.deleteSpectrumApp(token, policy.zoneId(), policy.appId());
            } catch (AetherException e) {
                if (e.code() != ErrorCode.NOT_FOUND) {
                    log(policy, actor, Action.DELETE, before, null, "The policy was deleted", e);
                    throw e;
                }
            }
            log(policy, actor, Action.DELETE, before, null, "The policy was deleted", null);
        }
        documents.delete(policy.id());
        context.resolveAlert("spectrum", policy.name());
        live.remove(policy.id());
    }

    private void log(SpectrumPolicy policy, String actor, Action action, String before, String after, String reason, RuntimeException failure) {
        log.add(actor, policy.id(), policy.zone(), action, "Spectrum " + policy.name() + ":" + policy.port(), before, after, reason, failure);
    }

    private void finish(SpectrumPolicy policy, Live state, State result, String message, List<String> origins) {
        state.failures = 0;
        state.retryAt = Instant.MIN;
        state.syncedAt = Instant.now();
        state.origins = origins;
        show(policy, state, result, message);
    }

    private void show(SpectrumPolicy policy, Live state, State result, String message) {
        boolean changed = state.state != result;
        state.state = result;
        state.message = message;
        if (changed) {
            context.publish("StatusChanged", READ, Map.of("id", policy.id(), "name", policy.name(), "state", result));
        }
        boolean alerting = result == State.CONFLICT || result == State.HOLDING || result == State.ERROR && state.failures >= 3;
        if (!Objects.equals(state.alerting, alerting)) {
            state.alerting = alerting;
            if (alerting) {
                context.alert("spectrum", AlertView.Severity.WARNING, policy.name(), "Spectrum application " + policy.name() + ": " + message);
            } else {
                context.resolveAlert("spectrum", policy.name());
            }
        }
    }

    private static Map<String, Object> body(SpectrumPolicy policy, String protocol, List<String> origins) {
        var body = new LinkedHashMap<String, Object>();
        body.put("dns", Map.of("type", "CNAME", "name", policy.name()));
        body.put("protocol", protocol);
        body.put("traffic_type", "direct");
        body.put("tls", "off");
        body.put("ip_firewall", true);
        body.put("proxy_protocol", policy.proxyProtocol() ? "v2" : "off");
        body.put("origin_direct", origins.stream().map(o -> "tcp://" + o).toList());
        return body;
    }

    private static boolean matches(JsonNode app, SpectrumPolicy policy, String protocol, List<String> origins) {
        return app.path("protocol").asString("").equals(protocol) && app.path("dns").path("name").asString("").equalsIgnoreCase(policy.name())
            && app.path("proxy_protocol").asString("off").equals(policy.proxyProtocol() ? "v2" : "off") && current(app).equals(origins);
    }

    private static List<String> current(JsonNode app) {
        var origins = new ArrayList<String>();
        if (app != null) {
            app.path("origin_direct").forEach(o -> origins.add(o.asString("").replaceFirst("^tcp://", "")));
        }
        return origins.stream().sorted().toList();
    }

    private <T> T locked(Supplier<T> work) {
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }
}
