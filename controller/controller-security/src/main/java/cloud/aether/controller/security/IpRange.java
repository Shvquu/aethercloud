package cloud.aether.controller.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Collection;

/** Matches addresses against single IPs and CIDR ranges. Host names are never resolved. */
public final class IpRange {
    private final byte[] network;
    private final int prefix;

    private IpRange(byte[] network, int prefix) {
        this.network = network;
        this.prefix = prefix;
    }

    public static IpRange parse(String text) {
        int slash = text.indexOf('/');
        var address = literal(slash < 0 ? text : text.substring(0, slash));
        int bits = address.length * 8;
        int prefix;
        try {
            prefix = slash < 0 ? bits : Integer.parseInt(text.substring(slash + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid range: " + text);
        }
        if (prefix < 0 || prefix > bits) {
            throw new IllegalArgumentException("Invalid range: " + text);
        }
        return new IpRange(address, prefix);
    }

    public static boolean isValid(String text) {
        try {
            parse(text);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static boolean anyContains(Collection<String> ranges, String address) {
        return ranges.stream().anyMatch(range -> parse(range).contains(address));
    }

    public boolean contains(String address) {
        var candidate = literal(address);
        if (candidate.length != network.length) {
            return false;
        }
        for (int bit = 0; bit < prefix; bit++) {
            int mask = 0x80 >>> bit % 8;
            if ((candidate[bit / 8] & mask) != (network[bit / 8] & mask)) {
                return false;
            }
        }
        return true;
    }

    private static byte[] literal(String text) {
        // Only characters of IP literals, so getByName cannot trigger a DNS lookup.
        if (!text.matches("[0-9.]{7,15}|[0-9a-fA-F:.]*:[0-9a-fA-F:.]*")) {
            throw new IllegalArgumentException("Not an IP address: " + text);
        }
        try {
            return InetAddress.getByName(text).getAddress();
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Not an IP address: " + text);
        }
    }
}
