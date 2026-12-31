package cloud.aether.cloudflare;

import cloud.aether.common.util.Ids;

/** Short random identifiers. They end up in the comments of DNS records, which are limited to 100 characters. */
final class Keys {
    private static final int LENGTH = 10;

    private Keys() {
    }

    static String random() {
        var id = Ids.next("x");
        return id.substring(id.length() - LENGTH);
    }
}
