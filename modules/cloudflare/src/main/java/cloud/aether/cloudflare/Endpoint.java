package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;

/**
 * Something players can connect to.
 *
 * @param host IP address or host name
 */
record Endpoint(String host, int port) {
    /** Reads {@code host:port} or {@code [ipv6]:port}. */
    static Endpoint parse(String text) {
        int colon = text.lastIndexOf(':');
        try {
            if (colon > 0) {
                int port = Integer.parseInt(text.substring(colon + 1).strip());
                var host = text.substring(0, colon).strip().replaceAll("^\\[|]$", "");
                if (port > 0 && port <= 65_535) {
                    var address = Addresses.parse(host);
                    return new Endpoint(address == null ? Addresses.hostname("Host", host) : Addresses.canonical(address), port);
                }
            }
        } catch (NumberFormatException e) {
            // Reported below.
        }
        throw AetherException.invalid("'" + text + "' must have the form host:port");
    }

    @Override
    public String toString() {
        return host.contains(":") ? "[" + host + "]:" + port : host + ":" + port;
    }
}
