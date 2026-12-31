package cloud.aether.cloudflare;

import java.time.Instant;
import java.util.List;

/**
 * What the module knows about a policy.
 *
 * @param message explanation for people when the state is not {@link State#SYNCED}
 * @param records records at Cloudflare that belong to the policy
 * @param pending changes that dry-run mode holds back
 */
record Status(State state, String message, List<String> notes, List<String> conflicts, List<DnsRecord> records, List<Change> pending, Instant syncedAt,
              Health health) {
    enum State {
        /** Not compared with Cloudflare yet. */
        UNKNOWN,
        SYNCED,
        /** Dry-run mode holds changes back. */
        PENDING,
        /** Records of somebody else are in the way. */
        CONFLICT,
        /** Nothing healthy to publish. Depending on the policy, the last records stay in place or there are none. */
        HOLDING,
        ERROR,
        PAUSED,
        REMOVING
    }

    /**
     * What public DNS answers.
     *
     * @param answers values by record, such as {@code A play.example.com}
     */
    record Health(Result result, String message, List<Answer> answers, Instant checkedAt) {
        enum Result {
            OK,
            /** Changed a moment ago; resolvers may still have the old answer. */
            PROPAGATING,
            MISMATCH,
            /** The resolver could not be asked. */
            UNKNOWN
        }

        record Answer(String record, List<String> values) {
        }
    }

    static Status of(State state, String message) {
        return new Status(state, message, List.of(), List.of(), List.of(), List.of(), null, null);
    }

    Status failed(String error) {
        return new Status(State.ERROR, error, notes, conflicts, records, pending, syncedAt, health);
    }

    Status with(Health checked) {
        return new Status(state, message, notes, conflicts, records, pending, syncedAt, checked);
    }
}
