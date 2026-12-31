package cloud.aether.cloudflare;

/**
 * One modification at Cloudflare, planned or done.
 *
 * @param before record before the change, null for {@link Action#CREATE}
 * @param after  record after the change, null for {@link Action#DELETE}
 * @param reason why the module does this, for people
 */
record Change(Action action, DnsRecord before, DnsRecord after, String reason) {
    enum Action {
        CREATE,
        UPDATE,
        DELETE,
        /** Puts AETHER's marker on a record that somebody else created. */
        ADOPT,
        /** Removes the marker and leaves the record. */
        RELEASE
    }

    DnsRecord record() {
        return after != null ? after : before;
    }
}
