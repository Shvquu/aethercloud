package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;

import java.time.Instant;
import java.util.List;

/**
 * A Spectrum application: Cloudflare accepts the players' TCP connections and forwards them to healthy origins.
 *
 * @param name          host name players enter; Cloudflare creates its DNS record itself
 * @param port          port at Cloudflare's edge
 * @param proxyGroup    proxy group whose usable proxies are the origins
 * @param origins       fixed origins as {@code address:port}, instead of a proxy group
 * @param proxyProtocol send the players' addresses to the origin (PROXY protocol v2); Velocity needs {@code haproxy-protocol = true}
 * @param probe         also require that the controller can open a TCP connection to an origin
 * @param appId         Cloudflare's identifier of the application. Spectrum has no comments, so this is the proof that AETHER made it
 */
record SpectrumPolicy(String id, String account, String zoneId, String zone, String name, Integer port, Boolean enabled, String proxyGroup, List<String> origins,
                      Boolean proxyProtocol, Boolean probe, String appId, Boolean removing, Instant createdAt) {
    private static final int MAX_ORIGINS = 50;

    SpectrumPolicy {
        port = port == null ? RecordPolicy.MINECRAFT_PORT : port;
        enabled = enabled == null || enabled;
        proxyGroup = proxyGroup == null || proxyGroup.isBlank() ? null : proxyGroup.strip();
        origins = origins == null ? List.of() : List.copyOf(origins);
        proxyProtocol = proxyProtocol != null && proxyProtocol;
        probe = probe != null && probe;
        removing = removing != null && removing;
    }

    SpectrumPolicy validated(Zone zone, boolean allowPrivate) {
        var host = Addresses.hostname("Name", name);
        require(host.endsWith("." + zone.name()) || host.equals(zone.name()), "The name '" + host + "' is not part of the zone " + zone.name());
        require(port > 0 && port <= 65_535, "The port must be between 1 and 65535");
        require(proxyGroup == null != origins.isEmpty(), "Use either fixed origins or a proxy group");
        require(origins.size() <= MAX_ORIGINS, "At most " + MAX_ORIGINS + " origins are possible");
        var checked = origins.stream().map(Endpoint::parse).distinct().map(origin -> {
            var address = Addresses.parse(origin.host());
            require(address != null, "'" + origin.host() + "' is not an IP address");
            require(allowPrivate || !Addresses.isPrivate(address), origin.host() + " is a private address, which Cloudflare can't reach");
            return origin.toString();
        }).toList();
        return new SpectrumPolicy(id, zone.account(), zone.id(), zone.name(), host, port, enabled, proxyGroup, checked, proxyProtocol, probe, appId, removing, createdAt);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw AetherException.invalid(message);
        }
    }

    SpectrumPolicy with(String newId, String app, boolean remove, Instant created) {
        return new SpectrumPolicy(newId, account, zoneId, zone, name, port, enabled, proxyGroup, origins, proxyProtocol, probe, app, remove, created);
    }
}
