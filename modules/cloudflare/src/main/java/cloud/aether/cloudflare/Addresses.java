package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;

import java.net.IDN;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/** Parses addresses and host names without ever asking DNS. */
final class Addresses {
    private static final Pattern IPV4 = Pattern.compile("(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?!$)|$)){4}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:]*:[0-9a-fA-F:.]*");
    private static final Pattern LABEL = Pattern.compile("[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?");

    private Addresses() {
    }

    /** The address in its canonical notation, or null if {@code text} is not an IP address. */
    static InetAddress parse(String text) {
        if (text == null || !IPV4.matcher(text).matches() && !IPV6.matcher(text).matches()) {
            return null;
        }
        try {
            // Only literals get here, so this does not resolve anything.
            return InetAddress.getByName(text);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    static boolean isIpv4(String text) {
        return parse(text) instanceof Inet4Address;
    }

    static boolean isIpv6(String text) {
        return parse(text) instanceof Inet6Address;
    }

    /** IPv6 in the short notation of RFC 5952, so that equal addresses are equal texts. */
    static String canonical(InetAddress address) {
        if (address instanceof Inet4Address) {
            return address.getHostAddress();
        }
        var bytes = address.getAddress();
        var groups = new int[8];
        for (int i = 0; i < 8; i++) {
            groups[i] = (bytes[2 * i] & 0xff) << 8 | bytes[2 * i + 1] & 0xff;
        }
        int start = -1;
        int length = 1;
        for (int i = 0; i < 8; i++) {
            int end = i;
            while (end < 8 && groups[end] == 0) {
                end++;
            }
            if (end - i > length) {
                start = i;
                length = end - i;
            }
            i = Math.max(i, end - 1);
        }
        var out = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i == start) {
                out.append("::");
                i += length - 1;
            } else {
                if (!out.isEmpty() && out.charAt(out.length() - 1) != ':') {
                    out.append(':');
                }
                out.append(Integer.toHexString(groups[i]));
            }
        }
        return out.toString();
    }

    /** True for addresses that the internet can't reach, such as those of a private network. */
    static boolean isPrivate(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        var b = address.getAddress();
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        return b.length == 4
            ? first == 0 || first >= 240 || first == 100 && (second & 0xc0) == 64 || first == 198 && (second & 0xfe) == 18
            : (first & 0xfe) == 0xfc;
    }

    /** A host name in the notation of DNS: lower case, Punycode, no trailing dot. */
    static String hostname(String what, String text) {
        try {
            var name = IDN.toASCII(text == null ? "" : text.strip().replaceAll("\\.$", ""), 0).toLowerCase(Locale.ROOT);
            var labels = name.split("\\.", -1);
            boolean valid = name.length() <= 253 && labels.length > 1;
            for (int i = 0; i < labels.length && valid; i++) {
                valid = LABEL.matcher(labels[i]).matches() || i == 0 && labels[i].equals("*");
            }
            if (valid && parse(name) == null) {
                return name;
            }
        } catch (IllegalArgumentException e) {
            // Reported below.
        }
        throw AetherException.invalid(what + " '" + text + "' is not a host name");
    }
}
