package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;
import cloud.aether.common.util.Ids;
import cloud.aether.common.util.Json;
import cloud.aether.module.Documents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Remembers every modification the module made or tried to make at Cloudflare. */
final class ChangeLog {
    private static final Logger LOG = LoggerFactory.getLogger(ChangeLog.class);

    /**
     * @param actor  who caused the change: a user, or {@link #AUTOMATIC}
     * @param target what was changed, such as {@code A play.example.com}
     * @param error  null if the change was made
     */
    record Entry(String id, Instant at, String actor, String policy, String zone, Change.Action action, String target, String before, String after,
                 String reason, String error) {
    }

    static final String AUTOMATIC = "automatic";

    private final Documents documents;
    private final int limit;

    ChangeLog(Documents documents, int limit) {
        this.documents = documents;
        this.limit = limit;
    }

    void add(String actor, String policy, String zone, Change change, RuntimeException failure) {
        var record = change.record();
        add(actor, policy, zone, change.action(), record.type() + " " + record.name(), text(change.before()), text(change.after()), change.reason(), failure);
    }

    void add(String actor, String policy, String zone, Change.Action action, String target, String before, String after, String reason, RuntimeException failure) {
        var entry = new Entry(Ids.next("chg"), Instant.now(), actor, policy, zone, action, target, before, after, reason,
            failure == null ? null : AetherException.describe(failure));
        if (failure == null) {
            LOG.info("{} {} in {}: {} -> {} ({}, {})", action, target, zone, before, after, reason, actor);
        } else {
            LOG.warn("{} {} in {} failed: {}", action, target, zone, entry.error());
        }
        documents.save(entry.id(), entry);
        documents.trim(limit);
    }

    private static String text(DnsRecord record) {
        return record == null ? null : record.content() + (record.proxied() ? ", proxied" : "") + (record.ttl() == 1 ? "" : ", TTL " + record.ttl());
    }

    /** Newest first. */
    List<Entry> latest(int count, String policy) {
        var entries = new ArrayList<Entry>();
        for (var document : documents.all().values()) {
            var entry = Json.mapper().treeToValue(document, Entry.class);
            if (policy == null || policy.equals(entry.policy())) {
                entries.addFirst(entry);
            }
        }
        return entries.subList(0, Math.min(count, entries.size()));
    }
}
