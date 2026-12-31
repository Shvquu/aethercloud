package cloud.aether.cloudflare;

/** DNS record types the module manages. */
enum RecordType {
    A,
    AAAA,
    CNAME,
    SRV,
    TXT;

    static RecordType of(String name) {
        for (var type : values()) {
            if (type.name().equals(name)) {
                return type;
            }
        }
        return null;
    }

    boolean canBeProxied() {
        return this == A || this == AAAA || this == CNAME;
    }
}
