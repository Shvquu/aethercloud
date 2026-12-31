package cloud.aether.cloudflare;

import cloud.aether.api.model.AlertView;
import cloud.aether.cloudflare.Change.Action;
import cloud.aether.cloudflare.Status.Health;
import cloud.aether.cloudflare.Status.State;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import cloud.aether.module.Documents;
import cloud.aether.module.ModuleContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps DNS in step with the policies.
 *
 * <p>What the policies want is calculated every few seconds from the state of the network, without asking Cloudflare. Cloudflare is
 * called when that result changes, and at a longer interval to find changes somebody made by hand.
 */
final class DnsSync {
    private static final Logger LOG = LoggerFactory.getLogger(DnsSync.class);
    private static final String READ = "modules.cloudflare.read";
    private static final Duration FIRST_RETRY = Duration.ofSeconds(15);
    private static final Duration LAST_RETRY = Duration.ofMinutes(10);
    /** Failures in a row before an alert is opened. */
    private static final int ALERT_AFTER = 3;
    /** Resolvers keep an answer at least this long in practice, whatever the TTL says. */
    private static final Duration PROPAGATION = Duration.ofMinutes(5);

    record View(RecordPolicy policy, Status status) {
    }

    private static final class Live {
        List<DnsRecord> applied;
        Desired desired;
        Status status = Status.of(State.UNKNOWN, "Not compared with Cloudflare yet");
        int failures;
        Instant retryAt = Instant.MIN;
        Instant changedAt = Instant.MIN;
        final Map<String, Boolean> alerts = new HashMap<>();
    }

    private final ModuleContext context;
    private final Settings settings;
    private final Accounts accounts;
    private final CloudflareApi api;
    private final Resolver resolver;
    private final Targets targets;
    private final Prober prober;
    private final ChangeLog log;
    private final Documents documents;
    private final String cloud;
    private final Map<String, Live> live = new ConcurrentHashMap<>();
    /** Everything that reads and then writes at Cloudflare happens under this lock. */
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicBoolean fullSync = new AtomicBoolean(true);
    private Instant nextFullSync = Instant.MIN;

    DnsSync(ModuleContext context, Settings settings, Accounts accounts, CloudflareApi api, Resolver resolver, Prober prober, ChangeLog log) {
        this.context = context;
        this.settings = settings;
        this.accounts = accounts;
        this.api = api;
        this.resolver = resolver;
        this.prober = prober;
        this.targets = new Targets(context.cloud(), prober, settings);
        this.log = log;
        this.documents = context.documents("records");
        this.cloud = installation(context.documents("state"));
    }

    /** Several installations may manage records in one zone, so each has an identifier that it keeps for good. */
    private static String installation(Documents state) {
        var stored = state.all().get("installation");
        if (stored != null) {
            return stored.path("id").asString("");
        }
        var id = Keys.random();
        state.save("installation", Map.of("id", id));
        return id;
    }

    private Marker marker(String policy) {
        return new Marker(cloud, policy);
    }

    // ---- policies --------------------------------------------------------------------------------------------------

    List<RecordPolicy> policies() {
        return documents.all().values().stream().map(d -> Json.mapper().treeToValue(d, RecordPolicy.class))
            .sorted(Comparator.comparing(RecordPolicy::zone).thenComparing(RecordPolicy::name).thenComparing(RecordPolicy::type)).toList();
    }

    private RecordPolicy require(String id) {
        return policies().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow(() -> AetherException.notFound("DNS policy", id));
    }

    List<View> views() {
        return policies().stream().map(this::view).toList();
    }

    View view(String id) {
        return view(require(id));
    }

    private View view(RecordPolicy policy) {
        var state = live.get(policy.id());
        var status = state == null ? Status.of(State.UNKNOWN, "Not compared with Cloudflare yet") : state.status;
        if (policy.removing()) {
            status = new Status(State.REMOVING, status.state() == State.ERROR ? status.message() : "The records are being removed", status.notes(), status.conflicts(),
                status.records(), status.pending(), status.syncedAt(), null);
        } else if (!policy.enabled()) {
            status = Status.of(State.PAUSED, "The records stay as they are and are not looked after");
        }
        return new View(policy, status);
    }

    boolean uses(String account) {
        return policies().stream().anyMatch(p -> p.account().equals(account));
    }

    /** Stores a new policy and brings DNS in line with it. A failure at Cloudflare shows in the status and is retried. */
    View create(RecordPolicy draft, String actor) {
        return locked(() -> {
            var policy = check(draft, null).withIdentity(Keys.random(), Instant.now());
            documents.save(policy.id(), policy);
            return apply(policy, actor);
        });
    }

    View change(String id, RecordPolicy draft, String actor) {
        return locked(() -> {
            var current = require(id);
            if (current.removing()) {
                throw AetherException.conflict("The policy is being removed");
            }
            var policy = check(draft, current).withIdentity(id, current.createdAt());
            if (!policy.zoneId().equals(current.zoneId())) {
                throw AetherException.invalid("A policy can't move to another zone. Create a new one there and delete this one");
            }
            documents.save(id, policy);
            return apply(policy, actor);
        });
    }

    private RecordPolicy check(RecordPolicy draft, RecordPolicy current) {
        var policy = resolveZone(draft).validated(settings);
        for (var other : policies()) {
            boolean self = current != null && other.id().equals(current.id());
            if (!self && other.type() == policy.type() && other.recordName().equals(policy.recordName()) && policy.type() != RecordType.TXT) {
                throw AetherException.conflict("There is already a policy for " + policy.type() + " " + policy.recordName());
            }
        }
        return policy;
    }

    /** Fills in the zone, which may be given by name only. */
    private RecordPolicy resolveZone(RecordPolicy d) {
        var zone = d.account() == null || d.account().isBlank() ? accounts.findZone(d.zone()) : accounts.zone(d.account(), d.zoneId() == null ? d.zone() : d.zoneId());
        return new RecordPolicy(d.id(), zone.account(), zone.id(), zone.name(), d.name(), d.type(), d.purpose(), d.enabled(), d.ttl(), d.proxied(), d.description(),
            d.values(), d.service(), d.priority(), d.weight(), d.port(), d.proxyGroup(), d.maxValues(), d.whenEmpty(), d.fallback(), d.withdrawDelaySeconds(),
            d.probe(), false, d.createdAt());
    }

    private View apply(RecordPolicy policy, String actor) {
        if (policy.enabled()) {
            syncZone(List.of(policy), actor, true);
        } else {
            forget(policy.id());
        }
        return view(policy);
    }

    /**
     * Deletes a policy and its records, or only the policy.
     *
     * @param keep leave the records in the zone, without AETHER's marker
     */
    void delete(String id, boolean keep, String actor) {
        locked(() -> {
            var policy = require(id);
            var token = accounts.token(policy.account());
            var zone = new ArrayList<>(api.records(token, policy.zoneId()));
            var marker = marker(id);
            if (settings.dryRun() && !Planner.owned(marker, zone).isEmpty()) {
                throw AetherException.conflict("The module is in dry-run mode, so the records of this policy can't be changed. Turn dry-run off first");
            }
            if (keep) {
                for (var change : Planner.release(marker, zone)) {
                    execute(token, policy, change, actor, zone);
                }
                remove(policy);
            } else {
                var removing = policy.asRemoving();
                documents.save(id, removing);
                syncZone(List.of(removing), actor, true);
            }
            return null;
        });
    }

    private void remove(RecordPolicy policy) {
        documents.delete(policy.id());
        var state = live.get(policy.id());
        if (state != null) {
            List.copyOf(state.alerts.keySet()).forEach(rule -> alert(policy, state, rule, null));
        }
        forget(policy.id());
    }

    private void forget(String policy) {
        live.remove(policy);
        targets.forget(policy);
    }

    // ---- previews and manual actions -------------------------------------------------------------------------------

    /** What saving this policy would do right now. */
    Plan preview(RecordPolicy draft) {
        return locked(() -> {
            var current = draft.id() == null ? null : require(draft.id());
            var policy = check(draft, current).withIdentity(current == null ? Keys.random() : current.id(), Instant.now());
            var zone = api.records(accounts.token(policy.account()), policy.zoneId());
            var marker = marker(policy.id());
            return Planner.plan(marker, targets.evaluate(marker, policy, Planner.owned(marker, zone), true, Instant.now()), zone);
        });
    }

    /** What the next synchronization of a stored policy does. */
    Plan plan(String id) {
        return locked(() -> {
            var policy = require(id);
            var zone = api.records(accounts.token(policy.account()), policy.zoneId());
            var marker = marker(id);
            return Planner.plan(marker, targets.evaluate(marker, policy, Planner.owned(marker, zone), true, Instant.now()), zone);
        });
    }

    View sync(String id, String actor) {
        return locked(() -> {
            var policy = require(id);
            if (!policy.enabled() && !policy.removing()) {
                throw AetherException.conflict("The policy is paused");
            }
            syncZone(List.of(policy), actor, false);
            return view(policy);
        });
    }

    /** Takes over the records that are in the way of a policy, or tells which ones those are. */
    List<Change> adopt(String id, boolean dryRun, String actor) {
        return locked(() -> {
            var policy = require(id);
            var token = accounts.token(policy.account());
            var zone = new ArrayList<>(api.records(token, policy.zoneId()));
            var marker = marker(id);
            var desired = targets.evaluate(marker, policy, Planner.owned(marker, zone), true, Instant.now());
            var changes = Planner.adoption(marker, policy, desired, zone);
            if (!dryRun) {
                if (settings.dryRun()) {
                    throw AetherException.conflict("The module is in dry-run mode, so no record can be changed. Turn dry-run off first");
                }
                for (var change : changes) {
                    execute(token, policy, change, actor, zone);
                }
                if (policy.enabled()) {
                    syncZone(List.of(policy), actor, true);
                }
            }
            return changes;
        });
    }

    // ---- synchronization -------------------------------------------------------------------------------------------

    /** Compares every policy with Cloudflare at the next opportunity. */
    void requestFullSync() {
        fullSync.set(true);
    }

    /** Runs every few seconds: calls Cloudflare only for policies whose result changed, and for all when a full comparison is due. */
    void tick() {
        lock.lock();
        try {
            var now = Instant.now();
            boolean full = fullSync.getAndSet(false) || !now.isBefore(nextFullSync);
            if (full) {
                nextFullSync = now.plusSeconds(settings.syncIntervalSeconds());
            }
            var due = new LinkedHashMap<String, List<RecordPolicy>>();
            for (var policy : policies()) {
                if ((policy.enabled() || policy.removing()) && isDue(policy, full, now)) {
                    due.computeIfAbsent(policy.account() + "/" + policy.zoneId(), z -> new ArrayList<>()).add(policy);
                }
            }
            due.values().forEach(policies -> syncZone(policies, ChangeLog.AUTOMATIC, false));
        } finally {
            lock.unlock();
        }
    }

    private boolean isDue(RecordPolicy policy, boolean full, Instant now) {
        var state = live.computeIfAbsent(policy.id(), id -> new Live());
        if (now.isBefore(state.retryAt)) {
            return false;
        }
        if (full || state.applied == null || state.failures > 0) {
            return true;
        }
        return !sameRecords(targets.evaluate(marker(policy.id()), policy, state.applied, false, now), state.desired);
    }

    private static boolean sameRecords(Desired a, Desired b) {
        if (b == null || a.hold() != b.hold() || a.records().size() != b.records().size()) {
            return false;
        }
        for (int i = 0; i < a.records().size(); i++) {
            if (!a.records().get(i).sameValue(b.records().get(i)) || !a.records().get(i).sameOptions(b.records().get(i))) {
                return false;
            }
        }
        return true;
    }

    /** Synchronizes policies of one zone, which is read only once. */
    private void syncZone(List<RecordPolicy> policies, String actor, boolean immediate) {
        List<DnsRecord> zone;
        String token;
        try {
            token = accounts.token(policies.getFirst().account());
            zone = new ArrayList<>(api.records(token, policies.getFirst().zoneId()));
        } catch (AetherException e) {
            policies.forEach(p -> failed(p, e));
            return;
        }
        for (var policy : policies) {
            try {
                sync(policy, token, zone, actor, immediate);
            } catch (AetherException e) {
                failed(policy, e);
            }
        }
    }

    private void sync(RecordPolicy policy, String token, List<DnsRecord> zone, String actor, boolean immediate) {
        var state = live.computeIfAbsent(policy.id(), id -> new Live());
        var marker = marker(policy.id());
        var desired = targets.evaluate(marker, policy, Planner.owned(marker, zone), immediate, Instant.now());
        var plan = Planner.plan(marker, desired, zone);
        if (!settings.dryRun()) {
            for (var change : plan.changes()) {
                execute(token, policy, change, actor, zone);
                state.changedAt = Instant.now();
            }
        }
        if (policy.removing() && Planner.owned(marker, zone).isEmpty()) {
            remove(policy);
            context.publish("PolicyRemoved", READ, Map.of("id", policy.id(), "name", policy.name()));
            return;
        }
        state.applied = List.copyOf(Planner.owned(marker, zone));
        state.desired = desired;
        state.failures = 0;
        state.retryAt = Instant.MIN;
        var pending = settings.dryRun() ? plan.changes() : List.<Change>of();
        var condition = !plan.conflicts().isEmpty() ? State.CONFLICT : !pending.isEmpty() ? State.PENDING
            : desired.hold() || desired.records().isEmpty() ? State.HOLDING : State.SYNCED;
        var message = switch (condition) {
            case CONFLICT -> "Records that AETHER does not manage are in the way";
            case PENDING -> "Dry-run mode holds back " + pending.size() + (pending.size() == 1 ? " change" : " changes");
            case HOLDING -> desired.hold() ? "Nothing healthy to publish; the last records stay in place" : "Nothing healthy to publish, so the name has no records";
            default -> null;
        };
        update(policy, state, new Status(condition, message, plan.notes(), plan.conflicts(), state.applied, pending, Instant.now(), state.status.health()));
        alert(policy, state, "dns-sync", null);
        alert(policy, state, "dns-conflict", plan.conflicts().isEmpty() ? null : String.join("; ", plan.conflicts()));
        boolean empty = policy.isDynamic() && (desired.hold() || desired.records().isEmpty() || isFallback(policy, desired));
        alert(policy, state, "dns-empty", empty ? "Nothing healthy to publish for " + policy.name() + ". " + switch (policy.whenEmpty()) {
            case KEEP -> desired.hold() ? "The last records stay in place" : "It has no records yet";
            case REMOVE -> "The name has no records now";
            case FALLBACK -> "The fallback is published";
        } : null);
    }

    private static boolean isFallback(RecordPolicy policy, Desired desired) {
        return policy.whenEmpty() == RecordPolicy.WhenEmpty.FALLBACK && desired.records().stream().filter(r -> r.type() == policy.type())
            .allMatch(r -> policy.fallback().stream().anyMatch(f -> r.content().equals(f) || r.type() == RecordType.SRV && r.target().equals(Endpoint.parse(f).host())));
    }

    private void failed(RecordPolicy policy, AetherException error) {
        var state = live.computeIfAbsent(policy.id(), id -> new Live());
        state.failures++;
        var pause = FIRST_RETRY.multipliedBy(1L << Math.min(10, state.failures - 1));
        state.retryAt = Instant.now().plus(pause.compareTo(LAST_RETRY) > 0 ? LAST_RETRY : pause);
        LOG.warn("Cannot synchronize {} {}: {}", policy.type(), policy.recordName(), error.getMessage());
        update(policy, state, state.status.failed(error.getMessage()));
        if (state.failures >= ALERT_AFTER) {
            alert(policy, state, "dns-sync", "DNS of " + policy.name() + " can't be synchronized: " + error.getMessage());
        }
    }

    private void update(RecordPolicy policy, Live state, Status status) {
        boolean changed = state.status.state() != status.state();
        state.status = status;
        if (changed) {
            context.publish("StatusChanged", READ, Map.of("id", policy.id(), "name", policy.name(), "state", status.state()));
        }
    }

    /** Opens or, with a null message, resolves an alert. The first call after a start also resolves what an earlier run left open. */
    private void alert(RecordPolicy policy, Live state, String rule, String message) {
        if (java.util.Objects.equals(state.alerts.put(rule, message != null), message != null)) {
            return;
        }
        var subject = policy.type() + " " + policy.recordName();
        if (message == null) {
            context.resolveAlert(rule, subject);
        } else {
            context.alert(rule, AlertView.Severity.WARNING, subject, message);
        }
    }

    /** Makes one change, logs it and updates {@code zone} accordingly. */
    private void execute(String token, RecordPolicy policy, Change change, String actor, List<DnsRecord> zone) {
        try {
            DnsRecord result = null;
            if (change.action() == Action.CREATE) {
                result = api.create(token, policy.zoneId(), change.after());
            } else {
                var current = current(token, policy, change);
                if (change.action() == Action.DELETE) {
                    if (current != null) {
                        api.delete(token, policy.zoneId(), current.id());
                    }
                } else if (current == null) {
                    throw AetherException.conflict("The record was deleted meanwhile; it is created again shortly");
                } else {
                    boolean commentOnly = change.action() == Action.ADOPT || change.action() == Action.RELEASE;
                    result = api.update(token, policy.zoneId(), current.id(), commentOnly ? Map.of("comment", change.after().comment()) : change.after().body());
                }
            }
            if (change.before() != null) {
                zone.removeIf(r -> r.id().equals(change.before().id()));
            }
            if (result != null) {
                zone.add(result);
            }
        } catch (AetherException e) {
            log.add(actor, policy.id(), policy.zone(), change, e);
            throw e;
        }
        log.add(actor, policy.id(), policy.zone(), change, null);
        var record = change.record();
        context.publish("DnsChanged", READ, Map.of("policy", policy.id(), "zone", policy.zone(), "action", change.action(), "type", record.type(), "name", record.name(),
            "value", record.content()));
    }

    /**
     * Reads a record again right before it is changed. The plan is based on a list that is some moments old, and a record whose marker
     * is gone belongs to somebody else now.
     */
    private DnsRecord current(String token, RecordPolicy policy, Change change) {
        DnsRecord current;
        try {
            current = api.record(token, policy.zoneId(), change.before().id());
        } catch (AetherException e) {
            if (e.code() == ErrorCode.NOT_FOUND) {
                return null;
            }
            throw e;
        }
        var expected = change.action() == Action.ADOPT ? null : marker(policy.id());
        if (current == null || !java.util.Objects.equals(expected, Marker.parse(current.comment()))) {
            throw AetherException.conflict("Somebody else changed the record " + change.before().name() + " meanwhile; nothing was done");
        }
        return current;
    }

    // ---- zones as they are -----------------------------------------------------------------------------------------

    /**
     * A record in a zone and who looks after it.
     *
     * @param policy the policy it belongs to, if any
     */
    record Listed(DnsRecord record, Owner owner, String policy) {
        enum Owner {
            /** Not managed by AETHER; the module never touches it. */
            FOREIGN,
            POLICY,
            /** Carries this installation's marker, but its policy does not exist, for example after restoring an old backup. */
            ORPHAN,
            OTHER_INSTALLATION
        }
    }

    List<Listed> records(Zone zone) {
        var known = new HashSet<>(policies().stream().map(RecordPolicy::id).toList());
        return api.records(accounts.token(zone.account()), zone.id()).stream().map(r -> {
            var marker = Marker.parse(r.comment());
            if (marker == null) {
                return new Listed(r, Listed.Owner.FOREIGN, null);
            }
            if (!marker.cloud().equals(cloud)) {
                return new Listed(r, Listed.Owner.OTHER_INSTALLATION, null);
            }
            return known.contains(marker.record()) ? new Listed(r, Listed.Owner.POLICY, marker.record()) : new Listed(r, Listed.Owner.ORPHAN, null);
        }).toList();
    }

    /** Deletes a record that this installation made for a policy that no longer exists. */
    void deleteOrphan(Zone zone, String id, String actor) {
        locked(() -> {
            if (settings.dryRun()) {
                throw AetherException.conflict("The module is in dry-run mode, so no record can be changed. Turn dry-run off first");
            }
            var orphan = records(zone).stream().filter(l -> l.record().id().equals(id)).findFirst().orElseThrow(() -> AetherException.notFound("DNS record", id));
            if (orphan.owner() != Listed.Owner.ORPHAN) {
                throw AetherException.conflict("Only records that AETHER left behind can be deleted here");
            }
            var change = new Change(Action.DELETE, orphan.record(), null, "The policy of the record no longer exists");
            try {
                api.delete(accounts.token(zone.account()), zone.id(), id);
            } catch (AetherException e) {
                log.add(actor, null, zone.name(), change, e);
                throw e;
            }
            log.add(actor, null, zone.name(), change, null);
            return null;
        });
    }

    // ---- health ----------------------------------------------------------------------------------------------------

    /** Endpoints of all policies that ask for a TCP probe. */
    Collection<Endpoint> probed() {
        var result = new HashSet<Endpoint>();
        policies().stream().filter(p -> p.enabled() && !p.removing() && p.probe()).forEach(p -> result.addAll(targets.endpoints(p)));
        return result;
    }

    /** Compares public DNS with the records that should be there. */
    void checkHealth() {
        for (var policy : policies()) {
            var state = live.get(policy.id());
            if (state == null || !policy.enabled() || policy.removing() || state.status.records().isEmpty()) {
                continue;
            }
            var records = state.status.records();
            var health = health(policy, records, state.changedAt);
            lock.lock();
            try {
                // The records may have changed while public DNS was asked.
                if (records.equals(state.status.records()) && live.get(policy.id()) == state) {
                    state.status = state.status.with(health);
                    if (health.result() != Health.Result.UNKNOWN) {
                        alert(policy, state, "dns-answer", health.result() == Health.Result.MISMATCH ? health.message() : null);
                    }
                }
            } finally {
                lock.unlock();
            }
        }
    }

    private Health health(RecordPolicy policy, List<DnsRecord> records, Instant changedAt) {
        var expected = new LinkedHashMap<String, List<DnsRecord>>();
        records.forEach(r -> expected.computeIfAbsent(r.type() + " " + r.name(), k -> new ArrayList<>()).add(r));
        var answers = new ArrayList<Health.Answer>();
        var problems = new ArrayList<String>();
        for (var entry : expected.entrySet()) {
            var first = entry.getValue().getFirst();
            // Resolvers don't answer for a wildcard itself, but for every name below it.
            var name = first.name().startsWith("*.") ? "aether-check" + first.name().substring(1) : first.name();
            List<String> values;
            try {
                values = resolver.resolve(name, first.proxied() && first.type() == RecordType.CNAME ? RecordType.A : first.type());
            } catch (IOException e) {
                return new Health(Health.Result.UNKNOWN, "Public DNS could not be asked: " + AetherException.describe(e), answers, Instant.now());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Health(Health.Result.UNKNOWN, "The check was interrupted", answers, Instant.now());
            }
            answers.add(new Health.Answer(entry.getKey(), values));
            var wanted = entry.getValue().stream().map(DnsRecord::content).toList();
            // Behind Cloudflare's proxy the answers are Cloudflare's own addresses.
            if (first.proxied() ? values.isEmpty() : !values.containsAll(wanted)) {
                problems.add(entry.getKey() + " answers " + (values.isEmpty() ? "nothing" : String.join(", ", values)) + (first.proxied() ? "" : " instead of " + String.join(", ", wanted)));
            }
        }
        if (problems.isEmpty()) {
            return new Health(Health.Result.OK, null, answers, Instant.now());
        }
        var settled = changedAt == Instant.MIN ? changedAt : changedAt.plus(PROPAGATION).plusSeconds(policy.ttl());
        var message = "Public DNS differs: " + String.join("; ", problems);
        return new Health(Instant.now().isBefore(settled) ? Health.Result.PROPAGATING : Health.Result.MISMATCH, message, answers, Instant.now());
    }

    private <T> T locked(java.util.function.Supplier<T> work) {
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }
}
