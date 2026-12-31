package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What an administrator wants to exist in DNS. The module derives the DNS records from it.
 *
 * <p>The values are either fixed ({@code values}) or follow the proxies of a group that can take players ({@code proxyGroup}).
 *
 * @param account              identifier of the {@link Account}
 * @param zoneId               Cloudflare's identifier of the zone
 * @param zone                 name of the zone
 * @param name                 complete host name inside the zone; players of a Minecraft network enter this
 * @param purpose              what the name is for; names for Minecraft clients can't use Cloudflare's HTTP proxy
 * @param enabled              false leaves the records as they are and stops looking after them
 * @param ttl                  seconds, 1 for Cloudflare's automatic value
 * @param values               A and AAAA: addresses, CNAME: one host name, SRV: {@code host:port}, TXT: texts
 * @param service              SRV only: service and protocol labels
 * @param priority             SRV only
 * @param weight               SRV only
 * @param port                 A and AAAA with {@code proxyGroup} or {@code probe}: the port players connect to. An address record can't carry
 *                             a port, so proxies on another one are left out; 0 accepts any port
 * @param proxyGroup           proxy group whose usable proxies are published
 * @param maxValues            most proxies to publish at the same time, 0 for all
 * @param whenEmpty            what to do while there is nothing healthy to publish
 * @param fallback             values for {@link WhenEmpty#FALLBACK}
 * @param withdrawDelaySeconds how long a value stays after its proxy went away, so that a restart does not change DNS
 * @param probe                also require that the controller can open a TCP connection to a value
 * @param removing             deletion was requested and waits for Cloudflare
 */
record RecordPolicy(String id, String account, String zoneId, String zone, String name, RecordType type, Purpose purpose, Boolean enabled, Integer ttl,
                    Boolean proxied, String description, List<String> values, String service, Integer priority, Integer weight, Integer port,
                    String proxyGroup, Integer maxValues, WhenEmpty whenEmpty, List<String> fallback, Integer withdrawDelaySeconds, Boolean probe,
                    Boolean removing, Instant createdAt) {

    enum Purpose {
        MINECRAFT,
        PROXY,
        INFRASTRUCTURE,
        DASHBOARD,
        API;

        /** Cloudflare's proxy for ordinary DNS records understands HTTP only. */
        boolean isHttp() {
            return this == DASHBOARD || this == API || this == INFRASTRUCTURE;
        }
    }

    /** What happens when no value is healthy. */
    enum WhenEmpty {
        /** Leave the last records in place: players see a timeout instead of an unknown host and recover without waiting for DNS. */
        KEEP,
        REMOVE,
        FALLBACK
    }

    static final int MINECRAFT_PORT = 25565;
    private static final String MINECRAFT_SERVICE = "_minecraft._tcp";
    private static final Pattern SERVICE = Pattern.compile("_[a-z0-9-]{1,62}\\._(tcp|udp|tls)");
    private static final int MAX_VALUES = 50;
    private static final int MAX_TXT = 2048;

    RecordPolicy {
        purpose = purpose == null ? Purpose.MINECRAFT : purpose;
        enabled = enabled == null || enabled;
        proxied = proxied != null && proxied;
        ttl = ttl != null ? ttl : proxyGroup == null || proxyGroup.isBlank() ? 1 : 60;
        description = description == null ? "" : description.strip();
        values = values == null ? List.of() : List.copyOf(values);
        priority = priority == null ? 0 : priority;
        weight = weight == null ? 0 : weight;
        port = port == null ? MINECRAFT_PORT : port;
        proxyGroup = proxyGroup == null || proxyGroup.isBlank() ? null : proxyGroup.strip();
        maxValues = maxValues == null ? 0 : maxValues;
        whenEmpty = whenEmpty == null ? WhenEmpty.KEEP : whenEmpty;
        fallback = fallback == null ? List.of() : List.copyOf(fallback);
        withdrawDelaySeconds = withdrawDelaySeconds == null ? 30 : withdrawDelaySeconds;
        probe = probe != null && probe;
        removing = removing != null && removing;
    }

    /** Checks everything and brings names and addresses into the notation of DNS. */
    RecordPolicy validated(Settings settings) {
        require(type != null, "Choose a record type: A, AAAA, CNAME, SRV or TXT");
        require(account != null && zoneId != null && zone != null, "Choose a zone");
        var domain = Addresses.hostname("Zone", zone);
        var host = Addresses.hostname("Name", name);
        require(host.equals(domain) || host.endsWith("." + domain), "The name '" + host + "' is not part of the zone " + domain);
        require(ttl == 1 || ttl >= 30 && ttl <= 86_400, "The TTL must be 1 for automatic, or between 30 and 86400 seconds");
        require(maxValues >= 0 && maxValues <= MAX_VALUES, "At most " + MAX_VALUES + " values can be published");
        require(withdrawDelaySeconds >= 0 && withdrawDelaySeconds <= 3600, "The withdraw delay must be between 0 and 3600 seconds");
        require(port >= 0 && port <= 65_535 && priority >= 0 && priority <= 65_535 && weight >= 0 && weight <= 65_535,
            "Port, priority and weight must be between 0 and 65535");
        require(description.length() <= 200, "The description is longer than 200 characters");
        if (proxied) {
            require(type.canBeProxied(), type + " records can't use Cloudflare's proxy");
            require(proxyGroup == null && purpose.isHttp(),
                "Cloudflare's proxy for DNS records only carries HTTP. Minecraft clients can't connect through it; use Spectrum instead");
        }
        String labels = null;
        if (type == RecordType.SRV) {
            require(!host.startsWith("*"), "SRV records can't be wildcards");
            labels = service == null || service.isBlank() ? MINECRAFT_SERVICE : service.strip().toLowerCase(Locale.ROOT);
            require(SERVICE.matcher(labels).matches(), "The service must look like _minecraft._tcp");
        }
        require(!probe || type != RecordType.CNAME && type != RecordType.TXT, type + " records have no port to probe");
        require(!probe || type == RecordType.SRV || port > 0, "Set the port to probe");
        List<String> fixed;
        if (proxyGroup != null) {
            require(type == RecordType.A || type == RecordType.AAAA || type == RecordType.SRV, type + " records can't follow a proxy group; use A, AAAA or SRV");
            require(values.isEmpty(), "Use either fixed values or a proxy group, not both");
            fixed = List.of();
        } else {
            fixed = values(values, settings);
            require(!fixed.isEmpty(), "Add at least one value or choose a proxy group");
            require(type != RecordType.CNAME || fixed.size() == 1, "A CNAME record has exactly one target");
            require(type != RecordType.CNAME || !fixed.getFirst().equals(host), "A CNAME record can't point to itself");
        }
        var spare = whenEmpty == WhenEmpty.FALLBACK ? values(fallback, settings) : List.<String>of();
        require(whenEmpty != WhenEmpty.FALLBACK || !spare.isEmpty(), "Add the fallback values");
        return new RecordPolicy(id, account, zoneId, domain, host, type, purpose, enabled, ttl, proxied, description, fixed, labels, priority, weight, port,
            proxyGroup, maxValues, whenEmpty, spare, withdrawDelaySeconds, probe, removing, createdAt);
    }

    private List<String> values(List<String> input, Settings settings) {
        require(input.size() <= MAX_VALUES, "At most " + MAX_VALUES + " values can be published");
        var result = new LinkedHashSet<String>();
        for (var value : input) {
            result.add(switch (type) {
                case A, AAAA -> address(value, settings);
                case CNAME -> Addresses.hostname("Target", value);
                case SRV -> service(value);
                case TXT -> {
                    require(!value.isEmpty() && value.length() <= MAX_TXT, "A text must have between 1 and " + MAX_TXT + " characters");
                    yield value;
                }
            });
        }
        return new ArrayList<>(result);
    }

    private static String service(String value) {
        var endpoint = Endpoint.parse(value);
        require(Addresses.parse(endpoint.host()) == null, "An SRV record points to a host name, not to the address " + endpoint.host());
        return endpoint.toString();
    }

    private String address(String value, Settings settings) {
        var address = Addresses.parse(value.strip());
        require(address != null && (address.getAddress().length == 4) == (type == RecordType.A),
            "'" + value + "' is not an " + (type == RecordType.A ? "IPv4" : "IPv6") + " address");
        require(settings.allowPrivateAddresses() || !Addresses.isPrivate(address),
            value + " is a private address, which would only reveal your internal network. Set allowPrivateAddresses if this DNS is meant for an internal network");
        return Addresses.canonical(address);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw AetherException.invalid(message);
        }
    }

    /** Name of the main record; the address records of SRV targets lie below {@link #name}. */
    String recordName() {
        return type == RecordType.SRV ? service + "." + name : name;
    }

    /** Whether values can come and go on their own. */
    boolean isDynamic() {
        return proxyGroup != null || probe;
    }

    /** Host name of a proxy below the policy's name, as target of an SRV record. */
    String hostOf(String proxy) {
        return proxy.toLowerCase(Locale.ROOT).replace('_', '-') + "." + name;
    }

    RecordPolicy withIdentity(String newId, Instant created) {
        return new RecordPolicy(newId, account, zoneId, zone, name, type, purpose, enabled, ttl, proxied, description, values, service, priority, weight, port,
            proxyGroup, maxValues, whenEmpty, fallback, withdrawDelaySeconds, probe, false, created);
    }

    RecordPolicy asRemoving() {
        return new RecordPolicy(id, account, zoneId, zone, name, type, purpose, enabled, ttl, proxied, description, values, service, priority, weight, port,
            proxyGroup, maxValues, whenEmpty, fallback, withdrawDelaySeconds, probe, true, createdAt);
    }
}
