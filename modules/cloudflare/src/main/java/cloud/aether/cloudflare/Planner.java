package cloud.aether.cloudflare;

import cloud.aether.cloudflare.Change.Action;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Compares the records a policy wants with those in the zone. This class decides what may be touched: only records that carry the
 * marker of this installation and of this policy are changed or deleted.
 */
final class Planner {
    private Planner() {
    }

    static Plan plan(Marker marker, Desired desired, List<DnsRecord> zone) {
        if (desired.hold()) {
            return new Plan(List.of(), List.of(), desired.notes());
        }
        var owned = new ArrayList<>(owned(marker, zone));
        var others = zone.stream().filter(r -> !marker.equals(Marker.parse(r.comment()))).toList();
        var changes = new ArrayList<Change>();
        var conflicts = new ArrayList<String>();
        var missing = new ArrayList<DnsRecord>();
        for (var wanted : desired.records()) {
            var existing = owned.stream().filter(wanted::sameValue).findFirst().orElse(null);
            if (existing == null) {
                missing.add(wanted);
            } else {
                owned.remove(existing);
                if (!wanted.sameOptions(existing)) {
                    changes.add(new Change(Action.UPDATE, existing, wanted, "The options of the record differ from the policy"));
                }
            }
        }
        for (var wanted : missing) {
            var conflict = conflict(wanted, others);
            var reusable = owned.stream().filter(r -> r.type() == wanted.type() && r.name().equals(wanted.name())).findFirst().orElse(null);
            // Changing a record that stands next to somebody else's is fine, adding one or repeating the same value is not.
            if (conflict != null && (reusable == null || others.stream().anyMatch(wanted::sameValue))) {
                conflicts.add(conflict);
            } else if (reusable != null) {
                owned.remove(reusable);
                changes.add(new Change(Action.UPDATE, reusable, wanted, "The value is out of date"));
            } else {
                changes.add(new Change(Action.CREATE, null, wanted, "The record is missing"));
            }
        }
        for (var obsolete : owned) {
            changes.add(new Change(Action.DELETE, obsolete, null, "The policy no longer includes this value"));
        }
        // New values appear before old ones go, so that the name never stops resolving. A CNAME can't stand next to other records
        // of its name, so whatever it replaces, or is replaced by, has to go first. The target of an SRV record exists before the
        // record and disappears after it.
        changes.sort(Comparator.comparingInt(change -> {
            boolean service = change.record().type() == RecordType.SRV;
            if (change.action() == Action.DELETE) {
                return blocks(change.before(), changes) ? 0 : service ? 3 : 4;
            }
            return service ? 2 : 1;
        }));
        return new Plan(List.copyOf(changes), List.copyOf(conflicts), desired.notes());
    }

    static List<DnsRecord> owned(Marker marker, List<DnsRecord> zone) {
        return zone.stream().filter(r -> marker.equals(Marker.parse(r.comment()))).toList();
    }

    private static boolean blocks(DnsRecord obsolete, List<Change> changes) {
        return changes.stream().filter(c -> c.action() == Action.CREATE && c.after().name().equals(obsolete.name()))
            .anyMatch(c -> c.after().type() == RecordType.CNAME || obsolete.type() == RecordType.CNAME);
    }

    private static String conflict(DnsRecord wanted, List<DnsRecord> others) {
        for (var other : others) {
            if (!other.name().equals(wanted.name())) {
                continue;
            }
            boolean cname = other.type() == RecordType.CNAME || wanted.type() == RecordType.CNAME;
            // Several TXT records at one name are normal: other services verify domains with them.
            boolean mixes = other.type() == wanted.type() && (wanted.type() != RecordType.TXT || other.content().equals(wanted.content()));
            if (cname || mixes) {
                var owner = Marker.parse(other.comment());
                return other.type() + " record " + other.name() + " with value " + other.content() + (owner == null ? " exists already and is not managed by AETHER"
                    : " belongs to another AETHER policy");
            }
        }
        return null;
    }

    /** The changes that put the records in the way of a policy under its control. Nothing but their comment changes. */
    static List<Change> adoption(Marker marker, RecordPolicy policy, Desired desired, List<DnsRecord> zone) {
        return zone.stream().filter(r -> Marker.parse(r.comment()) == null && r.type() == policy.type() && r.name().equals(policy.recordName()))
            .filter(r -> r.type() != RecordType.TXT || desired.records().stream().anyMatch(r::sameValue))
            .map(r -> new Change(Action.ADOPT, r, new DnsRecord(r.id(), r.type(), r.name(), r.content(), r.ttl(), r.proxied(), marker.toString()),
                "An administrator put the record under AETHER's control")).toList();
    }

    /** The changes that leave the records of a policy in place but without AETHER's marker. */
    static List<Change> release(Marker marker, List<DnsRecord> zone) {
        return owned(marker, zone).stream().map(r -> new Change(Action.RELEASE, r, new DnsRecord(r.id(), r.type(), r.name(), r.content(), r.ttl(), r.proxied(), ""),
            "An administrator took the record out of AETHER's control")).toList();
    }
}
