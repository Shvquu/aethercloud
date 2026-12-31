package cloud.aether.cloudflare;

import cloud.aether.api.model.ProxyEndpoint;
import cloud.aether.cloudflare.RecordPolicy.WhenEmpty;
import cloud.aether.common.AetherException;
import cloud.aether.module.Cloud;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** Turns policies into the records they want at this moment, from the state of the network. */
final class Targets {
    /** A value of a policy with everything DNS needs for it. {@code key} identifies it among the records that exist already. */
    private record Candidate(String key, Endpoint endpoint, List<DnsRecord> records) {
    }

    private final Cloud cloud;
    private final Prober prober;
    private final boolean allowPrivate;
    /** Since when the values of each policy are gone although they are still published. */
    private final Map<String, Map<String, Instant>> missing = new ConcurrentHashMap<>();

    Targets(Cloud cloud, Prober prober, Settings settings) {
        this.cloud = cloud;
        this.prober = prober;
        this.allowPrivate = settings.allowPrivateAddresses();
    }

    /**
     * @param applied   records of the policy that exist
     * @param immediate skips the withdraw delay, for changes by an administrator and for previews
     */
    Desired evaluate(Marker marker, RecordPolicy policy, List<DnsRecord> applied, boolean immediate, Instant now) {
        if (policy.removing()) {
            return new Desired(List.of(), false, List.of());
        }
        var notes = new ArrayList<String>();
        var comment = marker.toString();
        var candidates = policy.proxyGroup() == null ? fixed(policy, policy.values(), comment) : proxies(policy, comment, notes);
        if (!policy.isDynamic()) {
            return desired(records(candidates), false, notes);
        }
        var usable = new ArrayList<Candidate>();
        for (var candidate : candidates) {
            if (!policy.probe() || prober.isHealthy(candidate.endpoint())) {
                usable.add(candidate);
            } else {
                notes.add(candidate.endpoint() + " does not accept connections");
            }
        }
        var published = published(policy, applied);
        if (policy.maxValues() > 0 && usable.size() > policy.maxValues()) {
            // Values that are published already come first: DNS should change because of failures, not because players moved.
            usable.sort(Comparator.comparing(c -> !published.containsKey(c.key())));
            usable.subList(policy.maxValues(), usable.size()).clear();
        }
        var records = new ArrayList<>(records(usable));
        if (!immediate) {
            records.addAll(leaving(policy, candidates, usable, published, now, notes));
        }
        if (!records.isEmpty()) {
            return desired(records, false, notes);
        }
        notes.add(policy.proxyGroup() == null ? "None of the values accepts connections" : "The group " + policy.proxyGroup() + " has no proxy to publish");
        return switch (policy.whenEmpty()) {
            case KEEP -> desired(List.of(), !applied.isEmpty(), notes);
            case REMOVE -> desired(List.of(), false, notes);
            case FALLBACK -> desired(records(fixed(policy, policy.fallback(), comment)), false, notes);
        };
    }

    /** Everything a policy may publish, to probe it. */
    Collection<Endpoint> endpoints(RecordPolicy policy) {
        return (policy.proxyGroup() == null ? fixed(policy, policy.values(), "") : proxies(policy, "", new ArrayList<>())).stream().map(Candidate::endpoint).toList();
    }

    void forget(String policy) {
        missing.remove(policy);
    }

    private static Desired desired(List<DnsRecord> records, boolean hold, List<String> notes) {
        var distinct = new LinkedHashMap<String, DnsRecord>();
        records.forEach(r -> distinct.putIfAbsent(r.type() + " " + r.name() + " " + r.content(), r));
        return new Desired(distinct.values().stream().sorted(Comparator.comparing(DnsRecord::type).thenComparing(DnsRecord::name).thenComparing(DnsRecord::content)).toList(),
            hold, List.copyOf(notes));
    }

    private static List<DnsRecord> records(List<Candidate> candidates) {
        return candidates.stream().flatMap(c -> c.records().stream()).toList();
    }

    private static List<Candidate> fixed(RecordPolicy policy, List<String> values, String comment) {
        return values.stream().map(value -> {
            if (policy.type() == RecordType.SRV) {
                var endpoint = Endpoint.parse(value);
                return new Candidate(endpoint.host(), endpoint, List.of(service(policy, endpoint, comment)));
            }
            return new Candidate(value, new Endpoint(value, policy.port()), List.of(record(policy, policy.type(), policy.recordName(), value, comment)));
        }).toList();
    }

    private static DnsRecord service(RecordPolicy policy, Endpoint endpoint, String comment) {
        return record(policy, RecordType.SRV, policy.recordName(), DnsRecord.srv(policy.priority(), policy.weight(), endpoint.port(), endpoint.host()), comment);
    }

    private static DnsRecord record(RecordPolicy policy, RecordType type, String name, String content, String comment) {
        return new DnsRecord(null, type, name, content, policy.proxied() ? 1 : policy.ttl(), policy.proxied(), comment);
    }

    private List<Candidate> proxies(RecordPolicy policy, String comment, List<String> notes) {
        List<ProxyEndpoint> endpoints;
        try {
            endpoints = cloud.proxies(policy.proxyGroup());
        } catch (AetherException e) {
            notes.add(e.getMessage());
            return List.of();
        }
        var result = new ArrayList<Candidate>();
        for (var proxy : endpoints) {
            var address = Addresses.parse(proxy.address());
            if (address != null && !allowPrivate && Addresses.isPrivate(address)) {
                // The address itself stays out of the note: people who may see DNS policies may not be allowed to see nodes.
                notes.add(proxy.name() + " is left out: the public address of its root " + proxy.root() + " is a private one");
            } else if (policy.type() == RecordType.SRV) {
                result.add(serviceCandidate(policy, proxy, address == null ? null : Addresses.canonical(address), comment));
            } else if (address == null) {
                notes.add(proxy.name() + " is left out: its root " + proxy.root() + " has a host name as public address, which only an SRV policy can use");
            } else if (address.getAddress().length == 4 != (policy.type() == RecordType.A)) {
                notes.add(proxy.name() + " is left out: its root " + proxy.root() + " has no " + (policy.type() == RecordType.A ? "IPv4" : "IPv6") + " address");
            } else if (policy.port() != 0 && proxy.port() != policy.port()) {
                notes.add(proxy.name() + " is left out: it listens on port " + proxy.port() + ", but players connect to " + policy.port()
                    + ". Address records can't carry a port, SRV records can");
            } else {
                var value = Addresses.canonical(address);
                result.add(new Candidate(value, new Endpoint(value, proxy.port()), List.of(record(policy, policy.type(), policy.recordName(), value, comment))));
            }
        }
        return result;
    }

    /** An SRV record needs a host name as target, so a proxy with a plain address gets one below the policy's name. */
    private static Candidate serviceCandidate(RecordPolicy policy, ProxyEndpoint proxy, String address, String comment) {
        if (address == null) {
            var host = Addresses.hostname("Public address", proxy.address());
            var endpoint = new Endpoint(host, proxy.port());
            return new Candidate(host, endpoint, List.of(service(policy, endpoint, comment)));
        }
        var host = policy.hostOf(proxy.name());
        var type = Addresses.isIpv4(address) ? RecordType.A : RecordType.AAAA;
        return new Candidate(host, new Endpoint(address, proxy.port()),
            List.of(service(policy, new Endpoint(host, proxy.port()), comment), record(policy, type, host, address, comment)));
    }

    /** Groups existing records by the value they belong to. */
    private static Map<String, List<DnsRecord>> published(RecordPolicy policy, List<DnsRecord> applied) {
        var result = new LinkedHashMap<String, List<DnsRecord>>();
        for (var record : applied) {
            var key = policy.type() != RecordType.SRV ? record.content() : record.type() == RecordType.SRV ? record.target() : record.name();
            result.computeIfAbsent(key, k -> new ArrayList<>()).add(record);
        }
        return result;
    }

    /** Published values that are gone, but not for long enough to take them out of DNS. */
    private List<DnsRecord> leaving(RecordPolicy policy, List<Candidate> candidates, List<Candidate> usable, Map<String, List<DnsRecord>> published, Instant now,
                                    List<String> notes) {
        var gone = new HashSet<>(published.keySet());
        usable.forEach(c -> gone.remove(c.key()));
        // Healthy values can be missing here as well, because the policy publishes only some. Those can go at once.
        Set<String> healthy = new HashSet<>();
        candidates.stream().filter(c -> !policy.probe() || prober.isHealthy(c.endpoint())).forEach(c -> healthy.add(c.key()));
        gone.removeAll(healthy);
        if (policy.proxyGroup() == null) {
            // A fixed value that was removed from the policy has nothing to come back to.
            gone.retainAll(candidates.stream().map(Candidate::key).collect(Collectors.toSet()));
        }
        var since = missing.computeIfAbsent(policy.id(), id -> new ConcurrentHashMap<>());
        since.keySet().retainAll(gone);
        var result = new ArrayList<DnsRecord>();
        for (var key : gone.stream().sorted().toList()) {
            var end = since.computeIfAbsent(key, k -> now).plus(Duration.ofSeconds(policy.withdrawDelaySeconds()));
            if (now.isBefore(end) && !isFallback(policy, key)) {
                result.addAll(published.get(key));
                notes.add(key + " is unavailable and is withdrawn unless it returns within " + policy.withdrawDelaySeconds() + " seconds");
            }
        }
        return result;
    }

    private static boolean isFallback(RecordPolicy policy, String key) {
        return policy.whenEmpty() == WhenEmpty.FALLBACK && policy.fallback().stream()
            .anyMatch(f -> f.equals(key) || policy.type() == RecordType.SRV && Endpoint.parse(f).host().equals(key));
    }
}
