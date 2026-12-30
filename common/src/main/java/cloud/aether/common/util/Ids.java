package cloud.aether.common.util;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/** Generates sortable unique identifiers and validates user-chosen names. */
public final class Ids {
    private static final char[] ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz".toCharArray();
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,47}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private Ids() {
    }

    /** Returns {@code prefix_} followed by 48 bits of time and 80 random bits in base32. */
    public static String next(String prefix) {
        var random = new byte[10];
        RANDOM.nextBytes(random);
        long time = System.currentTimeMillis();
        var out = new StringBuilder(prefix.length() + 27).append(prefix).append('_');
        for (int shift = 45; shift >= 0; shift -= 5) {
            out.append(ALPHABET[(int) (time >>> shift) & 31]);
        }
        long buffer = 0;
        int bits = 0;
        for (byte b : random) {
            buffer = buffer << 8 | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                out.append(ALPHABET[(int) (buffer >>> bits) & 31]);
            }
        }
        return out.toString();
    }

    /** Names become directory names, process arguments and Velocity server names, so the alphabet is strict. */
    public static boolean isValidName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    public static String requireName(String what, String name) {
        if (!isValidName(name)) {
            throw cloud.aether.common.AetherException.invalid(
                what + " must be 1-48 characters of letters, digits, '-' or '_' and start with a letter or digit");
        }
        return name;
    }
}
